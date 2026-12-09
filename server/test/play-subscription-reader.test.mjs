import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {normalizePlaySubscription,createPlaySubscriptionReader,subscriptionRecheckHint} from '../core/play-subscription-reader.mjs';

const now=Date.parse('2026-12-09T00:00:00Z');
const config={packageName:'com.haebi.fitpartner',productId:'fixture-monthly',basePlanId:'monthly',accountDigest:'a'.repeat(64)};
const token='fixture_purchase_reference_1234';
const tokenDigest=createHash('sha256').update(token).digest('hex');
const raw=()=>({kind:'androidpublisher#subscriptionPurchaseV2',startTime:'2026-12-08T00:00:00Z',
 subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',
 externalAccountIdentifiers:{obfuscatedExternalAccountId:config.accountDigest},
 lineItems:[{productId:config.productId,expiryTime:'2027-01-08T00:00:00Z',offerDetails:{basePlanId:config.basePlanId},autoRenewingPlan:{autoRenewEnabled:true}}]});
const normalize=(v,extra={})=>normalizePlaySubscription(v,{config,tokenDigest,verifiedAt:now,revoked:false,...extra});
test('normalization drops raw tokens, orders and account profile data',()=>{
 const body={...raw(),linkedPurchaseToken:'fixture_previous_reference_1234',subscribeWithGoogleInfo:{emailAddress:'fixture@example.invalid'}};
 const s=normalize(body);
 assert.equal(s.tokenDigest,tokenDigest);assert.equal(s.accountDigest,config.accountDigest);
 assert.ok(s.linkedTokenDigest);assert.equal(JSON.stringify(s).includes('example.invalid'),false);
 assert.equal(JSON.stringify(s).includes(body.linkedPurchaseToken),false);
});
test('wrong binding, multiple items, offers, test purchases and missing revocation fail closed',()=>{
 for(const item of [ {...raw(),externalAccountIdentifiers:{obfuscatedExternalAccountId:'b'.repeat(64)}},
   {...raw(),lineItems:[]},{...raw(),lineItems:[...raw().lineItems,...raw().lineItems]},
   {...raw(),lineItems:[{...raw().lineItems[0],offerDetails:{basePlanId:'monthly',offerId:'discount'}}]}])
   assert.throws(()=>normalize(item),e=>e.code==='purchase_binding_mismatch');
 assert.throws(()=>normalize({...raw(),testPurchase:{}}),e=>e.code==='test_purchase_not_production');
 assert.throws(()=>normalize(raw(),{revoked:undefined}),e=>e.code==='revocation_check_required');
});
test('official GET adapter uses configured package, bounded response and trusted identity only',async()=>{
 let calls=0;
 const reader=createPlaySubscriptionReader({getAccessToken:async()=> 'fixture-oauth-value',
   getRevocationStatus:async digest=>{assert.equal(digest,tokenDigest);return false;},clock:()=>now,
   transport:async(url,options)=>{
    calls++;assert.equal(url,'https://androidpublisher.googleapis.com/androidpublisher/v3/applications/com.haebi.fitpartner/purchases/subscriptionsv2/tokens/'+token);
    assert.equal(options.method,'GET');assert.equal(options.redirect,'error');
    assert.equal(options.headers.authorization,'Bearer fixture-oauth-value');
    return new Response(JSON.stringify(raw()),{status:200});
   }});
 const r=await reader(token,config);
 assert.equal(r.decision.aiAllowed,true);assert.equal(calls,1);assert.equal(JSON.stringify(r).includes(token),false);
 await assert.rejects(reader(token,{...config,packageName:'other'}),e=>e.code==='billing_config_required');
 assert.equal(calls,1);
});
test('provider failure and unknown revocation do not return a grant or leak upstream error',async()=>{
 const deps={getAccessToken:async()=> 'fixture-oauth-value',clock:()=>now,getRevocationStatus:async()=>false};
 for(const [status,code] of [[404,'purchase_not_found'],[429,'play_verification_unavailable'],[500,'play_verification_unavailable']]){
  const reader=createPlaySubscriptionReader({...deps,transport:async()=>new Response('fixture upstream detail',{status})});
  await assert.rejects(reader(token,config),e=>e.code===code&&!e.message.includes('upstream'));
 }
 const bad=createPlaySubscriptionReader({...deps,transport:async()=>new Response(JSON.stringify(raw())),getRevocationStatus:async()=>null});
 await assert.rejects(bad(token,config),e=>e.code==='revocation_check_required');
 const revoked=createPlaySubscriptionReader({...deps,transport:async()=>new Response(JSON.stringify(raw())),getRevocationStatus:async()=>true});
 assert.equal((await revoked(token,config)).decision.aiAllowed,false);
});
test('RTDN is a digest-only recheck hint, never a grant',()=>{
 const n=subscriptionRecheckHint({packageName:config.packageName,subscriptionNotification:{purchaseToken:token,notificationType:12}});
 assert.deepEqual(n,{tokenDigest,requiresRecheck:true,revocationHint:true});
 assert.throws(()=>subscriptionRecheckHint({packageName:'other',subscriptionNotification:{purchaseToken:token,notificationType:4}}),e=>e.code==='invalid_subscription_notification');
});
