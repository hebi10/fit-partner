import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {createPlayAcknowledgement,eligibleForAcknowledgement} from '../runtime/play-acknowledgement.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
const now=Date.parse('2026-12-11T00:00:00Z');
const token='fixture_purchase_lifecycle_1234';
const config={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly',accountDigest:'a'.repeat(64)};
const snapshot={...config,tokenDigest:createHash('sha256').update(token).digest('hex'),verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,
 subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',acknowledgementState:'ACKNOWLEDGEMENT_STATE_PENDING',revoked:false,testPurchase:false};
test('only fresh bound active unacknowledged purchases can be acknowledged',()=>{
 assert.equal(eligibleForAcknowledgement(snapshot,config,now),true);
 for(const changed of [{testPurchase:true},{revoked:true},{subscriptionState:'SUBSCRIPTION_STATE_PENDING'},
  {subscriptionState:'SUBSCRIPTION_STATE_ON_HOLD'},{expiresAt:now},{startAt:now+1},{verifiedAt:now-1000000},
  {accountDigest:'b'.repeat(64)},{acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED'}])
  assert.equal(eligibleForAcknowledgement({...snapshot,...changed},config,now),false);
});
test('acknowledgement is gated, bound, official POST and never retries blindly',async()=>{
 let calls=0;
 const ack=createPlayAcknowledgement({enabled:true,clock:()=>now,getAccessToken:async()=> 'fixture-oauth-value',
  transport:async(url,options)=>{
   calls++;assert.equal(url,'https://androidpublisher.googleapis.com/androidpublisher/v3/applications/com.haebi.fitpartner/purchases/subscriptions/fixture_monthly/tokens/'+token+':acknowledge');
   assert.equal(options.method,'POST');assert.equal(options.redirect,'error');assert.equal(options.body,'{}');
   return new Response(null,{status:204});
  }});
 assert.equal(await ack(token,config,snapshot),true);
 await assert.rejects(ack('fixture_wrong_purchase_1234',config,snapshot),e=>e.code==='purchase_ack_not_eligible');
 assert.equal(calls,1);
 assert.throws(()=>createPlayAcknowledgement({getAccessToken:async()=>''}),e=>e.code==='billing_ack_disabled');
 const bad=createPlayAcknowledgement({enabled:true,clock:()=>now,getAccessToken:async()=> 'fixture-oauth-value',
  transport:async()=>{calls++;throw Error('private upstream detail')}});
 await assert.rejects(bad(token,config,snapshot),e=>e.code==='purchase_ack_unconfirmed'&&!e.message.includes('upstream'));
 assert.equal(calls,2);
});
test('purchase must be explicitly enabled with profile and verified billing runtime',async()=>{
 const deps={auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},
  allowedAppIds:['fixture-app'],db:{doc(){throw Error('Unexpected DB access')},runTransaction(){throw Error('Unexpected DB access')}}};
 const h=createRuntime(deps);
 await assert.rejects(h({path:'/v1/billing/config',method:'GET'}),e=>e.code==='billing_sync_disabled');
 assert.throws(()=>createRuntime({...deps,features:{billingPurchase:true}}),e=>e.code==='billing_purchase_config_required');
 assert.throws(()=>createRuntime({...deps,features:{profile:true,billingPurchase:true}}),e=>e.code==='billing_purchase_config_required');
});
