import {createHash,timingSafeEqual} from 'node:crypto';
import {PolicyError} from './policy.mjs';
import {classifyVerifiedPlay} from './subscription-policy.mjs';

const PACKAGE='com.haebi.fitpartner';
const fail=(status,code)=>{throw new PolicyError(status,code)};
const sha=v=>createHash('sha256').update(v,'utf8').digest('hex');
const validToken=v=>typeof v==='string'&&v.length>=16&&v.length<=4096&&/^[A-Za-z0-9._~:+/-]+$/.test(v);
const isDigest=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const date=v=>{
  if(v===undefined||v===null)return null;
  if(typeof v!=='string'||!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?(?:Z|[+-]\d{2}:\d{2})$/.test(v))fail(502,'invalid_play_timestamp');
  const n=Date.parse(v);if(!Number.isSafeInteger(n)||n<0)fail(502,'invalid_play_timestamp');return n;
};
function requireConfig(c){
  if(c?.packageName!==PACKAGE||typeof c.productId!=='string'||!/^[a-z0-9._]{1,100}$/.test(c.productId)||
     typeof c.basePlanId!=='string'||!/^[a-z0-9-]{1,63}$/.test(c.basePlanId)||!isDigest(c.accountDigest))
    fail(503,'billing_config_required');
}
function sameDigest(a,b){return isDigest(a)&&isDigest(b)&&timingSafeEqual(Buffer.from(a,'hex'),Buffer.from(b,'hex'));}

export function normalizePlaySubscription(raw,{config,tokenDigest,verifiedAt,revoked}){
  requireConfig(config);
  if(!isDigest(tokenDigest)||!Number.isSafeInteger(verifiedAt)||verifiedAt<0||
    !raw||typeof raw!=='object'||Array.isArray(raw)||raw.kind!=='androidpublisher#subscriptionPurchaseV2')
    fail(502,'invalid_play_response');
  if(!sameDigest(raw.externalAccountIdentifiers?.obfuscatedExternalAccountId,config.accountDigest))fail(403,'purchase_binding_mismatch');
  if(Object.hasOwn(raw,'testPurchase'))fail(403,'test_purchase_not_production');
  if(typeof revoked!=='boolean')fail(503,'revocation_check_required');
  const lines=raw.lineItems;
  // The product contract is one ordinary auto-renewing monthly base plan.
  if(!Array.isArray(lines)||lines.length!==1)fail(403,'purchase_binding_mismatch');
  const line=lines[0];
  if(line?.productId!==config.productId||line.offerDetails?.basePlanId!==config.basePlanId||
      line.offerDetails?.offerId!=null||!line.autoRenewingPlan||line.prepaidPlan||line.autoRenewingPlan.installmentDetails)
    fail(403,'purchase_binding_mismatch');
  const linked=raw.linkedPurchaseToken;
  if(linked!==undefined&&!validToken(linked))fail(502,'invalid_play_response');
  if(typeof raw.subscriptionState!=='string'||typeof raw.acknowledgementState!=='string')fail(502,'invalid_play_response');
  // No raw purchase token, order ID, email, account details or arbitrary provider body in persistence.
  return {
    packageName:PACKAGE,productId:config.productId,basePlanId:config.basePlanId,
    accountDigest:config.accountDigest,tokenDigest,
    ...(linked!==undefined?{linkedTokenDigest:sha(linked)}:{}),
    verifiedAt,startAt:date(raw.startTime),expiresAt:date(line.expiryTime),
    subscriptionState:raw.subscriptionState,acknowledgementState:raw.acknowledgementState,
    revoked,testPurchase:false
  };
}
async function boundedJson(response){
  const reader=response.body?.getReader();
  if(!reader)fail(502,'invalid_play_response');
  let size=0;const chunks=[];
  try{
    while(true){
      const {value,done}=await reader.read();if(done)break;
      size+=value.byteLength;
      if(size>262144){await reader.cancel().catch(()=>{});fail(502,'play_response_too_large')}
      chunks.push(Buffer.from(value));
    }
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  }catch(e){if(e instanceof PolicyError)throw e;fail(502,'invalid_play_response')}
  finally{reader.releaseLock()}
}

/** Real GET request adapter, not installed or activated by this module.
 * The operator supplies an ADC-backed access token reader and verified revocation lookup.
 * Call only after server authentication, App Check, ownership and rate limit enforcement.
 * Never expose the token, URL containing token, or provider error text to logs or responses.
 */
export function createPlaySubscriptionReader({getAccessToken,getRevocationStatus,transport=fetch,clock=()=>Date.now()}={}){
  if(typeof getAccessToken!=='function'||typeof getRevocationStatus!=='function'||typeof transport!=='function')throw Error('Server verification dependencies required');
  return async function read(purchaseToken,config){
    requireConfig(config);
    if(!validToken(purchaseToken))fail(400,'invalid_purchase_token');
    const tokenDigest=sha(purchaseToken);
    let response,raw;
    try{
      const accessToken=await getAccessToken();
      if(typeof accessToken!=='string'||!accessToken||accessToken.length>16384||/[\r\n]/.test(accessToken))fail(503,'play_credentials_required');
      const url='https://androidpublisher.googleapis.com/androidpublisher/v3/applications/'+PACKAGE+'/purchases/subscriptionsv2/tokens/'+encodeURIComponent(purchaseToken);
      response=await transport(url,{method:'GET',headers:{authorization:'Bearer '+accessToken,accept:'application/json'},redirect:'error',signal:AbortSignal.timeout(10000)});
      if(response.status===404||response.status===410)fail(404,'purchase_not_found');
      if(!response.ok)fail(503,'play_verification_unavailable');
      raw=await boundedJson(response);
    }catch(e){if(e instanceof PolicyError)throw e;fail(503,'play_verification_unavailable')}
    // A missing revocation reconciliation result is not evidence of a non-revoked purchase.
    let revoked;
    try{revoked=await getRevocationStatus(tokenDigest)}catch{fail(503,'revocation_check_required')}
    const verifiedAt=clock();
    const snapshot=normalizePlaySubscription(raw,{config,tokenDigest,verifiedAt,revoked});
    return {snapshot,decision:classifyVerifiedPlay(snapshot,config,verifiedAt)};
  };
}

/** RTDN is only a re-verification hint, not an entitlement or identity assertion.
 * Must be invoked after authenticating the Pub/Sub envelope at the server boundary.
 */
export function subscriptionRecheckHint(notification){
  if(notification?.packageName!==PACKAGE||!notification.subscriptionNotification||
      notification.testNotification||notification.oneTimeProductNotification)fail(400,'invalid_subscription_notification');
  const n=notification.subscriptionNotification;
  if(!validToken(n.purchaseToken)||!Number.isSafeInteger(n.notificationType)||n.notificationType<1)fail(400,'invalid_subscription_notification');
  // Returns only digest; trusted worker must look up encrypted token separately.
  return {tokenDigest:sha(n.purchaseToken),requiresRecheck:true,revocationHint:n.notificationType===12};
}
