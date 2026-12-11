import test from 'node:test';
import assert from 'node:assert/strict';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {RuntimeAccountProfile} from '../runtime/account-profile.mjs';
import {RuntimeMealTextLedger,createMealTextHandler} from '../runtime/meal-text-ledger.mjs';
import {RuntimeReportLedger,createReportAiHandler} from '../runtime/report-ledger.mjs';
import {ownerKey,digest} from '../runtime/runtime-contract.mjs';
import {TRIAL_MS} from '../core/policy.mjs';
assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'nutrition-report-candidate');
const db=getFirestore(app,'nutrition-report-test');
const now=Date.parse('2026-12-10T00:00:00Z');
const pricing={version:'fixture-v1',model:'fixture-model',inputMilliKrwPerMillion:1000000,outputMilliKrwPerMillion:2000000,
 inputCeiling:2048,outputLimit:512,globalMonthlyBudgetMilliKrw:100000};
const billing={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly'};
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,
 externalAiAccepted:true,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const a='fixture-nutrition-a',b='fixture-nutrition-b',c='fixture-nutrition-c';
const options={pricing,billing,clock:()=>now};
const account=uid=>db.doc('runtimeAccounts/'+ownerKey(uid));
const req=(key='fixture-nutrition-request-01')=>({foodName:'합성 식단',amountGrams:150,requestKey:key,foodOnlyConfirmed:true});
const usage={inputTokens:100,outputTokens:20};
const estimate={status:'estimated',estimated:true,requiresUserConfirmation:true,kcalMin:180,kcalMax:260,
 proteinMinG:30,proteinMaxG:40,carbMinG:0,carbMaxG:5,fatMinG:3,fatMaxG:10};
test('durable meal estimates and local report selection share quotas and retain consent boundaries',{timeout:120000},async()=>{
 try{
  const profiles=new RuntimeAccountProfile(db,{clock:()=>now});
  for(const uid of [a,b,c]){
   await profiles.save(uid,{profile,expectedRevision:0});
   await account(uid).update({trial:{everUsed:true,planId:'fixture-plan',startedAt:now-1000,expiresAt:now-1000+TRIAL_MS}});
  }
  const meal=new RuntimeMealTextLedger(db,options),report=new RuntimeReportLedger(db,options);
  let calls=0;
  const handler=createMealTextHandler({verifyIdentity:async()=>a,ledger:meal,provider:async(food)=>{
   calls++;assert.deepEqual(food,{foodName:'합성 식단',amountGrams:150});return {usage,estimate};
  }});
  const call=body=>handler({method:'POST',path:'/v1/ai/meal-text',headers:{},body});
  await assert.rejects(call({...req(),foodOnlyConfirmed:false}),e=>e.code==='food_confirmation_required');
  const pending=await meal.reserve(a,req());
  const reportInput={periodKey:'week:2026-W50',factIds:['sleep','safety'],requestKey:'fixture-local-report-01'};
  await assert.rejects(report.reserveLocal(a,reportInput),e=>e.code==='request_in_flight');
  await meal.checkForSend(a,pending.id);
  const done=await meal.settle(a,pending.id,{usage,estimate});
  assert.deepEqual(done.estimate,estimate);
  assert.deepEqual((await call(req())).estimate,estimate);assert.equal(calls,0);
  const requestRow=(await db.doc('runtimeAiRequests/'+pending.id).get()).data();
  assert.equal(Object.hasOwn(requestRow,'foodName'),false);
  assert.equal(Object.hasOwn(requestRow,'food'),false);
  assert.equal(Object.hasOwn(requestRow,'amountGrams'),false);
  const second=await call(req('fixture-nutrition-request-02'));assert.equal(second.status,'settled');assert.equal(calls,1);
  await assert.rejects(call(req('fixture-nutrition-request-03')),e=>e.code==='budget_or_quota_limit');
  await assert.rejects(report.reserveLocal(a,{...reportInput,periodKey:'day:2026-12-10'}),e=>e.code==='trial_weekly_report_only');
  await assert.rejects(report.reserveLocal(a,{...reportInput,weightGrams:70000}),e=>e.code==='invalid_local_report_request');
  const h=createReportAiHandler({enabled:true,verifyIdentity:async()=>a,ledger:report,provider:async ids=>{
   assert.deepEqual(ids,['sleep','safety']);return {usage,factIds:['sleep']};
  }});
  const reportCall=body=>h({method:'POST',path:'/v1/ai/local-report',headers:{},body});
  assert.deepEqual((await reportCall(reportInput)).factIds,['sleep','safety']);
  assert.equal((await reportCall(reportInput)).replay,true);
  await assert.rejects(reportCall({...reportInput,requestKey:'fixture-local-report-02'}),e=>e.code==='report_period_exists');
  const reportId='local-'+digest(['local-report-v1',reportInput.periodKey,['sleep','safety']]);
  const stored=(await db.doc('runtimeReports/'+digest([ownerKey(a),reportId])).get()).data();
  assert.equal(stored.source,'device_fact_availability');
  assert.deepEqual(stored.factIds,['sleep','safety']);
  assert.equal(Object.hasOwn(stored,'metrics'),false);
  const shared=(await db.doc('runtimeAiUsage/'+digest([ownerKey(a),'trial'])).get()).data();
  assert.equal(shared.mealTextCount,2);assert.equal(shared.count,1);assert.equal(shared.spent,420);
  const revoked=await meal.reserve(b,req());
  await profiles.save(b,{profile:{...profile,externalAiAccepted:false},expectedRevision:1});
  await assert.rejects(meal.checkForSend(b,revoked.id),e=>e.code==='consent_or_account_required');
  await meal.releaseUnsent(b,revoked.id);
  assert.equal((await db.doc('runtimeAiUsage/'+digest([ownerKey(b),'trial'])).get()).data().mealTextCount,0);
  const unknown=await meal.reserve(c,req());
  await meal.unknown(c,unknown.id);
  assert.equal((await meal.reserve(c,req())).status,'unknown');
  await assert.rejects(report.reserveLocal(c,reportInput),e=>e.code==='request_in_flight');
 }finally{await db.terminate();await deleteApp(app)}
});
