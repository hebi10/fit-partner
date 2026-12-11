import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {RuntimeAccountProfile} from '../runtime/account-profile.mjs';
import {RuntimeBillingSync} from '../runtime/billing-sync.mjs';
import {billingConfigFor} from '../runtime/billing-config.mjs';
import {ownerKey,readAccess} from '../runtime/runtime-contract.mjs';
import {TRIAL_MS} from '../core/policy.mjs';
assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'billing-lifecycle-candidate');
const db=getFirestore(app,'billing-lifecycle-test');
let now=Date.parse('2026-12-11T00:00:00Z');
const billing={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly'};
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,
 externalAiAccepted:true,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const a='fixture-billing-lifecycle-a',b='fixture-billing-lifecycle-b',c='fixture-billing-lifecycle-c';
const token='fixture_lifecycle_purchase_01',pendingToken='fixture_lifecycle_purchase_02',replacement='fixture_lifecycle_purchase_03';
const sha=t=>createHash('sha256').update(t).digest('hex');
const account=uid=>db.doc('runtimeAccounts/'+ownerKey(uid));
const snapshot=(uid,t,extra={})=>({...billing,accountDigest:ownerKey(uid),tokenDigest:sha(t),
 verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',
 acknowledgementState:'ACKNOWLEDGEMENT_STATE_PENDING',revoked:false,testPurchase:false,...extra});
test('purchase config, pre-ack binding, authoritative reread, pending and terminal replacement',{timeout:120000},async()=>{
 try{
  const profiles=new RuntimeAccountProfile(db,{clock:()=>now});
  for(const uid of [a,b,c])await profiles.save(uid,{profile,expectedRevision:0});
  const options={billing,features:{profile:true,billingRefresh:true,billingPurchase:true},now};
  assert.equal((await billingConfigFor(db,a,options)).purchaseAllowed,false);
  await account(a).update({trial:{everUsed:true,planId:'fixture-plan',startedAt:now-TRIAL_MS-1000,expiresAt:now-1000}});
  assert.equal((await billingConfigFor(db,a,options)).purchaseAllowed,true);
  assert.equal((await billingConfigFor(db,a,{...options,features:{profile:true,billingRefresh:true}})).purchaseAllowed,false);
  let current=snapshot(a,token),calls=0,reads=0;
  const sync=new RuntimeBillingSync(db,{enabled:true,billing,clock:()=>now,
   reader:async()=>{reads++;return {snapshot:current}},
   acknowledge:async(t,config,s)=>{
    calls++;assert.equal(t,token);assert.equal(config.accountDigest,ownerKey(a));
    const bound=(await db.doc('runtimePurchaseBindings/'+sha(t)).get()).data();
    assert.equal(bound.owner,ownerKey(a));assert.equal(bound.ackAttemptAt,now);
    const before=(await account(a).get()).data();assert.throws(()=>readAccess(before,ownerKey(a),now,billing));
    now++;current={...s,verifiedAt:now,acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED'};
   }});
  // Capture access denial immediately before calling the acknowledgement adapter.
  let awaitAccountSnapshot;
  const readOnly=new RuntimeBillingSync(db,{enabled:true,billing,clock:()=>now,reader:async()=>({snapshot:current})});
  assert.equal((await readOnly.refresh(a,{purchaseToken:token})).state,'acknowledgement_required');
  awaitAccountSnapshot=(await account(a).get()).data();
  assert.throws(()=>readAccess(awaitAccountSnapshot,ownerKey(a),now,billing));
  const done=await sync.refresh(a,{purchaseToken:token});
  assert.equal(done.state,'paid_active');assert.equal(calls,1);assert.equal(reads,2);
  assert.equal(readAccess((await account(a).get()).data(),ownerKey(a),now,billing).tier,'paid');
  assert.equal((await billingConfigFor(db,a,{...options,now})).purchaseAllowed,false);
  assert.equal((await sync.refresh(a,{purchaseToken:token})).state,'paid_active');assert.equal(calls,1);
  await assert.rejects(sync.refresh(b,{purchaseToken:token}),e=>e.code==='purchase_binding_mismatch');
  current=snapshot(b,pendingToken,{subscriptionState:'SUBSCRIPTION_STATE_PENDING'});
  assert.equal((await sync.refresh(b,{purchaseToken:pendingToken})).state,'pending');assert.equal(calls,1);
  current=snapshot(a,replacement,{acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED'});
  await assert.rejects(sync.refresh(a,{purchaseToken:replacement}),e=>e.code==='replacement_verification_required');
  now++;
  current=snapshot(a,token,{subscriptionState:'SUBSCRIPTION_STATE_EXPIRED',acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',startAt:now-10000,expiresAt:now-1000});
  assert.equal((await sync.refresh(a,{purchaseToken:token})).state,'expired');
  now++;
  current=snapshot(a,replacement,{acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED'});
  assert.equal((await sync.refresh(a,{purchaseToken:replacement})).state,'paid_active');
  assert.equal((await db.doc('runtimePurchaseBindings/'+sha(token)).get()).data().replaced,true);
  // Unknown acknowledgement must not activate entitlement or trigger immediate repeated writes.
  const third='fixture_lifecycle_purchase_04';
  const unconfirmed=snapshot(c,third);let uncertainCalls=0;
  const uncertain=new RuntimeBillingSync(db,{enabled:true,billing,clock:()=>now,
   reader:async()=>({snapshot:{...unconfirmed,verifiedAt:now}}),
   acknowledge:async()=>{uncertainCalls++;throw Error('fixture timeout')}});
  assert.equal((await uncertain.refresh(c,{purchaseToken:third})).state,'acknowledgement_required');
  assert.equal((await uncertain.refresh(c,{purchaseToken:third})).state,'acknowledgement_required');
  assert.equal(uncertainCalls,1);
  const cAccount=(await account(c).get()).data();assert.throws(()=>readAccess(cAccount,ownerKey(c),now,billing));
 }finally{await db.terminate();await deleteApp(app)}
});
