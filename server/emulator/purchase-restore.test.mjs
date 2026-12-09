import test from 'node:test';
import assert from 'node:assert/strict';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {DemoPurchaseRestore} from '../core/demo-purchase-restore.mjs';
assertDemoEnvironment();
test('emulator restore binding is durable and cannot attach purchase to another owner',{timeout:90000},async()=>{
 const app=initializeApp({projectId:DEMO_PROJECT},'purchase-restore-test');
 const db=getFirestore(app);
 const now=Date.parse('2026-12-09T00:00:00Z');
 const config={packageName:'com.haebi.fitpartner',productId:'fixture-monthly',basePlanId:'monthly',accountDigest:'a'.repeat(64)};
 const snapshot={...config,tokenDigest:'b'.repeat(64),verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,
   subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',revoked:false,testPurchase:false};
 const options={clock:()=>now,verifyFixturePurchase:async()=>structuredClone(snapshot)};
 const request={purchaseReference:'fixture-purchase-restore-1234'};
 try{
  const one=await new DemoPurchaseRestore(db,options).restore('fixture-billing-a',request,config);
  assert.deepEqual(one,{demoOnly:true,state:'paid_active',previewAiAllowed:true,expiresAt:now+86400000});
  const two=await new DemoPurchaseRestore(db,options).restore('fixture-billing-a',request,config);
  assert.deepEqual(two,one);
  await assert.rejects(new DemoPurchaseRestore(db,options).restore('fixture-billing-b',request,config),e=>e.code==='purchase_already_bound');
  await assert.rejects(new DemoPurchaseRestore(db,options).restore('fixture-billing-a',{...request,paid:true},config),e=>e.code==='fixture_reference_required');
  assert.equal((await db.doc('internalBilling/demoPurchaseBindings').get()).exists,true);
 }finally{await db.terminate();await deleteApp(app);}
});
