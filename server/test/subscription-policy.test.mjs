import test from 'node:test';
import assert from 'node:assert/strict';
import {classifyVerifiedPlay,FixturePurchaseRegistry,resolveServiceAccess,MAX_VERIFICATION_AGE_MS,TARGET_PRICE_KRW} from '../core/subscription-policy.mjs';
import {TRIAL_MS} from '../core/policy.mjs';
const now=Date.parse('2026-12-09T00:00:00Z');
const config={packageName:'com.haebi.fitpartner',productId:'fixture-monthly',basePlanId:'fixture-base',accountDigest:'a'.repeat(64)};
const snapshot={...config,tokenDigest:'b'.repeat(64),verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',revoked:false,testPurchase:false};
const classify=extra=>classifyVerifiedPlay({...snapshot,...extra},config,now);
const err=(fn,code)=>assert.throws(fn,e=>e.code===code);
test('active, valid grace and canceled-unexpired recognized',()=>{
 for(const [s,d] of [['ACTIVE','paid_active'],['IN_GRACE_PERIOD','paid_grace'],['CANCELED','paid_canceled']]){
  const result=classify({subscriptionState:'SUBSCRIPTION_STATE_'+s});
  assert.equal(result.aiAllowed,true);assert.equal(result.state,d);
 }
 assert.equal(TARGET_PRICE_KRW,9900);
});
test('pending, paused, hold, expired, canceled pending, unknown and revoked deny new AI',()=>{
 for(const state of ['PENDING','PAUSED','ON_HOLD','EXPIRED','PENDING_PURCHASE_CANCELED','UNSPECIFIED','UNKNOWN'])
  assert.equal(classify({subscriptionState:'SUBSCRIPTION_STATE_'+state}).aiAllowed,false);
 assert.equal(classify({revoked:true}).state,'revoked');
 assert.equal(classify({expiresAt:now}).state,'expired');
});
test('missing acknowledgement, stale and future verification deny',()=>{
 assert.equal(classify({acknowledgementState:'ACKNOWLEDGEMENT_STATE_PENDING'}).state,'acknowledgement_required');
 assert.equal(classify({verifiedAt:now-MAX_VERIFICATION_AGE_MS-1}).state,'verification_required');
 assert.equal(classify({verifiedAt:now+1}).aiAllowed,false);
 assert.equal(classify({revoked:undefined}).aiAllowed,false);
});
test('wrong package, product, base plan, account and test purchase rejected',()=>{
 for(const change of [{packageName:'other'},{productId:'other'},{basePlanId:'other'},{accountDigest:'c'.repeat(64)},{tokenDigest:'invalid'}])
  err(()=>classify(change),'purchase_binding_mismatch');
 err(()=>classify({testPurchase:true}),'test_purchase_not_production');
});
test('same purchase cannot attach to two accounts or accept stale verification',()=>{
 const r=new FixturePurchaseRegistry();
 assert.equal(r.apply('fixture-a',snapshot,config,now).aiAllowed,true);
 assert.equal(r.apply('fixture-a',snapshot,config,now).replay,true);
 err(()=>r.apply('fixture-b',snapshot,config,now),'purchase_already_bound');
 err(()=>r.apply('fixture-a',{...snapshot,verifiedAt:now-1},config,now),'stale_verification');
 err(()=>r.apply('fixture-a',{...snapshot,revoked:true},config,now),'conflicting_verification');
});
test('pending replacement retains current access, active linked replacement supersedes old',()=>{
 const r=new FixturePurchaseRegistry();r.apply('fixture-a',snapshot,config,now);
 const replacement={...snapshot,tokenDigest:'d'.repeat(64),linkedTokenDigest:snapshot.tokenDigest,verifiedAt:now+1000,subscriptionState:'SUBSCRIPTION_STATE_PENDING'};
 assert.equal(r.apply('fixture-a',replacement,config,now+1000).aiAllowed,false);
 assert.equal(r.get('fixture-a',config,now+1000).state,'paid_active');
 const active={...replacement,verifiedAt:now+2000,subscriptionState:'SUBSCRIPTION_STATE_ACTIVE'};
 assert.equal(r.apply('fixture-a',active,config,now+2000).aiAllowed,true);
 err(()=>r.apply('fixture-a',{...snapshot,verifiedAt:now+3000},config,now+3000),'purchase_replaced');
 assert.equal(r.get('fixture-a',config,now+2000).state,'paid_active');
 err(()=>r.apply('fixture-b',{...active,tokenDigest:'e'.repeat(64)},config,now+2000),'linked_purchase_owner_unknown');
});
test('trial lasts precisely 168h and cannot start from missing persisted plan',()=>{
 const access={accountActive:true,adult:true,aiConsent:true,paid:{state:'none',aiAllowed:false},now};
 const trial={everUsed:true,planId:'fixture-plan',startedAt:now,expiresAt:now+TRIAL_MS};
 assert.equal(resolveServiceAccess({...access,trial}).state,'trial_active');
 assert.equal(resolveServiceAccess({...access,trial,now:now+TRIAL_MS}).state,'trial_expired');
 assert.equal(resolveServiceAccess({...access,trial:{...trial,planId:null}}).aiAllowed,false);
 assert.equal(resolveServiceAccess({...access,trial:{...trial,expiresAt:now+TRIAL_MS+1}}).aiAllowed,false);
});
test('revocation, stale paid access and consent block AI but preserve local records and deletion',()=>{
 const access={accountActive:true,adult:true,aiConsent:true,now,trial:{everUsed:true,planId:'fixture-plan',startedAt:now,expiresAt:now+TRIAL_MS}};
 for(const paid of [{state:'revoked',aiAllowed:false},{state:'hold',aiAllowed:false},{state:'paid_active',aiAllowed:true,expiresAt:now+10000,verifiedAt:now-MAX_VERIFICATION_AGE_MS-1}]){
  const r=resolveServiceAccess({...access,paid});
  assert.equal(r.aiAllowed,false);assert.equal(r.localRecordsAllowed,true);assert.equal(r.exportDeleteAllowed,true);assert.equal(r.autoCharge,false);
 }
 assert.equal(resolveServiceAccess({...access,aiConsent:false,paid:classify({})}).aiAllowed,false);
});
