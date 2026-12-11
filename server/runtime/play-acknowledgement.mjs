import {createHash} from 'node:crypto';
import {validInt,validateBillingConfig,fail} from './runtime-contract.mjs';
import {classifyVerifiedPlay} from '../core/subscription-policy.mjs';

/** Only a freshly verified, active, bound production purchase may be acknowledged.
 * No acknowledgement of pending, expired, revoked, test or unknown purchases.
 */
export function eligibleForAcknowledgement(snapshot,config,now){
 try{
  const decision=classifyVerifiedPlay(snapshot,config,now);
  return decision.state==='acknowledgement_required'&&snapshot.subscriptionState==='SUBSCRIPTION_STATE_ACTIVE'&&
   snapshot.acknowledgementState==='ACKNOWLEDGEMENT_STATE_PENDING'&&validInt(snapshot.startAt,0,now)&&
   validInt(snapshot.expiresAt,now+1,Number.MAX_SAFE_INTEGER)&&snapshot.expiresAt>snapshot.startAt;
 }catch{return false}
}
export function createPlayAcknowledgement({enabled=false,getAccessToken,transport=fetch,clock=()=>Date.now()}={}){
 if(enabled!==true||typeof getAccessToken!=='function'||typeof transport!=='function')fail(503,'billing_ack_disabled');
 return async (token,config,snapshot)=>{
  const product=validateBillingConfig(config);
  if(typeof token!=='string'||token.length<16||token.length>4096||!/^[A-Za-z0-9._~:+/-]+$/.test(token)||
    snapshot?.tokenDigest!==createHash('sha256').update(token,'utf8').digest('hex')||
    !eligibleForAcknowledgement(snapshot,config,clock()))fail(403,'purchase_ack_not_eligible');
  try{
   const access=await getAccessToken();
   if(typeof access!=='string'||!access||access.length>16384||/[\r\n]/.test(access))fail(503,'play_credentials_required');
   const url='https://androidpublisher.googleapis.com/androidpublisher/v3/applications/'+product.packageName+
    '/purchases/subscriptions/'+encodeURIComponent(product.productId)+'/tokens/'+encodeURIComponent(token)+':acknowledge';
   const response=await transport(url,{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),
    headers:{authorization:'Bearer '+access,'content-type':'application/json',accept:'application/json'},body:'{}'});
   if(!response.ok){await response.body?.cancel().catch(()=>{});fail(503,'purchase_ack_unconfirmed')}
   await response.body?.cancel().catch(()=>{});
  }catch{fail(503,'purchase_ack_unconfirmed')}
  // Never return an entitlement based on this mutation's status; a fresh GET is required.
  return true;
 };
}
