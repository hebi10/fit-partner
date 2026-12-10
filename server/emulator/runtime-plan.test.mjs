import test from 'node:test';
import assert from 'node:assert/strict';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {preparePlanPreview} from '../core/plan-engine.mjs';
import {RuntimeAccountProfile} from '../runtime/account-profile.mjs';
import {RuntimePlanLedger,createPlanHandler} from '../runtime/plan-ledger.mjs';
import {RuntimeReportLedger} from '../runtime/report-ledger.mjs';
import {digest,ownerKey} from '../runtime/runtime-contract.mjs';
import {TRIAL_MS} from '../core/policy.mjs';
assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'runtime-plan-candidate');
const db=getFirestore(app,'plan-runtime-test');
const start=Date.parse('2026-12-10T00:00:00Z');
const pricing={version:'fixture-v1',model:'fixture-model',inputMilliKrwPerMillion:1000000,outputMilliKrwPerMillion:2000000,
 inputCeiling:2048,outputLimit:1024,globalMonthlyBudgetMilliKrw:100000};
const billing={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly'};
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,
 externalAiAccepted:true,heightCm:'175',weightKg:'70',goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const exercise=(id,movement)=>({id,movement,difficulty:'beginner',equipment:[],restrictionTags:[],cues:['fixture'],
 reviewStatus:'approved',reviewer:'SYNTHETIC TEST ONLY',reviewedAt:'2026-12-10'});
const catalog={catalogVersion:'synthetic-only',releaseReady:true,exercises:[exercise('fixture-push','horizontal_push'),
 exercise('fixture-pull','horizontal_pull'),exercise('fixture-lower','hinge')]};
const prepare=input=>({...preparePlanPreview({...input,catalog,catalogAdapter:{validate:()=>true,eligible:()=>true}}),catalogDigest:digest(catalog)});
const account=uid=>db.doc('runtimeAccounts/'+ownerKey(uid));
const sharedUsage=(uid,window='trial')=>db.doc('runtimeAiUsage/'+digest([ownerKey(uid),window]));
const request=(key='fixture-plan-request-01',extra={})=>({requestKey:key,expectedProfileRevision:1,startDate:'2026-12-10',visitOffsets:[0,2,4],activeSymptoms:false,trialConsent:true,...extra});
const selectionFor=p=>({days:p.visits.map(offset=>({offset,pushExerciseId:'fixture-push',pullExerciseId:'fixture-pull',lowerExerciseId:'fixture-lower'}))});
const resultFor=p=>({usage:{inputTokens:100,outputTokens:20},selection:selectionFor(p)});
async function fixtureAccount(){
 const response=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-emulator-key',
  {method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({email:'runtime-plan-user@example.invalid',password:'SyntheticTestOnly-1234',returnSecureToken:true})});
 assert.equal(response.status,200);return response.json();
}
test('real isolated Firestore reservation, idempotent first trial, shared budget and safe revocation',{timeout:120000},async()=>{
 try{
  let now=start,calls=0;
  const signedIn=await fixtureAccount(),a=signedIn.localId,b='fixture-plan-b',c='fixture-plan-c',d='fixture-plan-d',e='fixture-plan-e',f='fixture-plan-f';
  const profiles=new RuntimeAccountProfile(db,{clock:()=>now});
  for(const uid of [a,b,c,d,e,f])await profiles.save(uid,{profile,expectedRevision:0});
  const ledger=new RuntimePlanLedger(db,{pricing,billing,clock:()=>now,prepare});
  const canonical=new RuntimePlanLedger(db,{pricing,billing,clock:()=>now});
  const identity=createFirebaseIdentityVerifier({auth:getAuth(app),appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app']});
  const handler=createPlanHandler({verifyIdentity:identity,ledger,provider:async p=>{calls++;return resultFor(p)}});
  const headers={authorization:'Bearer '+signedIn.idToken,'x-firebase-appcheck':'fixture-app'};
  const call=body=>handler({method:'POST',path:'/v1/ai/plan',headers,body});
  await assert.rejects(canonical.reserve(a,request()),x=>x.code==='reviewed_catalog_required');
  await assert.rejects(call(request('fixture-plan-request-00',{activeSymptoms:true})),x=>x.code==='safety_check_required');
  await assert.rejects(call(request('fixture-plan-request-00',{trialConsent:false})),x=>x.code==='entitlement_required');
  await assert.rejects(handler({method:'POST',path:'/v1/ai/plan',headers:{...headers,authorization:'Bearer invalid'},body:request()}),x=>x.code==='invalid_credentials');
  assert.equal(calls,0);
  assert.equal((await account(a).get()).data().trial,undefined);
  assert.equal((await db.doc('runtimeAiControl/global').get()).exists,false);
  const [one,two]=await Promise.all([call(request()),call(request())]);
  assert.equal(calls,1);assert.equal([one,two].filter(x=>x.replay).length,1);
  const first=[one,two].find(x=>!x.replay);
  assert.equal(first.trialActivated,true);
  assert.equal(first.plan.days.length,7);
  const initial=(await account(a).get()).data();
  assert.equal(initial.trial.planId,first.plan.planId);assert.equal(initial.trial.expiresAt-initial.trial.startedAt,TRIAL_MS);
  assert.equal(initial.revision,2);
  assert.equal((await call(request())).plan.planId,first.plan.planId);
  assert.equal(calls,1);
  assert.equal((await handler({method:'GET',path:'/v1/plans/current',headers})).plan.planId,first.plan.planId);
  assert.equal((await ledger.current(b)).status,'none');
  await assert.rejects(call(request('fixture-plan-request-02')),x=>x.code==='trial_ineligible');
  const secondReq=request('fixture-plan-request-02',{trialConsent:false});
  const reserved=await ledger.reserve(a,secondReq);
  const reportId='fixture-report-one';
  await db.doc('runtimeReports/'+digest([ownerKey(a),reportId])).set({ownerKey:ownerKey(a),reportId,ready:true,revision:1,periodKey:'week:2026-W50',factIds:['sleep']});
  const reports=new RuntimeReportLedger(db,{pricing,billing,clock:()=>now});
  await assert.rejects(reports.reserve(a,{reportId,requestKey:'fixture-report-req-01'}),x=>x.code==='request_in_flight');
  const replacement=await ledger.settle(a,reserved.id,resultFor(await ledger.prepareForSend(a,reserved.id)));
  assert.equal(replacement.trialActivated,false);
  assert.notEqual(replacement.plan.planId,first.plan.planId);
  assert.equal((await account(a).get()).data().trial.planId,first.plan.planId);
  assert.equal((await sharedUsage(a).get()).data().planCount,2);
  assert.equal((await sharedUsage(a).get()).data().spent,280);
  await assert.rejects(call(request('fixture-plan-request-03',{trialConsent:false})),x=>x.code==='budget_or_quota_limit');
  const before=await ledger.reserve(b,request());
  await profiles.save(b,{profile:{...profile,externalAiAccepted:false},expectedRevision:1});
  await assert.rejects(ledger.prepareForSend(b,before.id),x=>x.code==='consent_or_account_required');
  assert.equal((await ledger.releaseUnsent(b,before.id)).status,'released');
  assert.equal((await sharedUsage(b).get()).data().planCount,0);
  assert.equal((await account(b).get()).data().trial,undefined);
  const sent=await ledger.reserve(c,request()),context=await ledger.prepareForSend(c,sent.id);
  await profiles.save(c,{profile:{...profile,externalAiAccepted:false},expectedRevision:1});
  assert.equal((await ledger.settle(c,sent.id,resultFor(context))).plan,null);
  assert.equal((await account(c).get()).data().trial,undefined);
  assert.equal((await sharedUsage(c).get()).data().spent,140);
  const invalid=await ledger.reserve(f,request());
  assert.equal((await ledger.settle(f,invalid.id,{usage:{inputTokens:100,outputTokens:20},selection:{days:[]}})).plan,null);
  assert.equal((await account(f).get()).data().trial,undefined);
  const unknown=await ledger.reserve(d,request());
  await ledger.unknown(d,unknown.id);
  assert.equal((await ledger.reserve(d,request())).status,'unknown');
  await assert.rejects(ledger.reserve(d,request('fixture-plan-request-02')),x=>x.code==='request_in_flight');
  await account(e).update({everPurchased:true,paid:{...billing,accountDigest:ownerKey(e),tokenDigest:'a'.repeat(64),
   verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',
   acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',revoked:false,testPurchase:false}});
  await assert.rejects(ledger.reserve(e,request()),x=>x.code==='trial_ineligible');
  const paid=await ledger.reserve(e,request('fixture-plan-request-02',{trialConsent:false}));
  const over=await ledger.settle(e,paid.id,{usage:{inputTokens:10000,outputTokens:20},selection:selectionFor(prepare({profile,startDate:'2026-12-10',visitOffsets:[0,2,4],activeSymptoms:false}))});
  assert.equal(over.plan,null);
  assert.equal((await db.doc('runtimeAiControl/global').get()).data().halted,true);
  now+=TRIAL_MS;
  assert.equal((await ledger.current(a)).status,'ready');
  await assert.rejects(ledger.reserve(a,request('fixture-plan-request-04',{trialConsent:false,startDate:'2026-12-17'})),x=>x.code==='entitlement_required');
  await profiles.save(a,{profile:{...profile,restrictions:['knee']},expectedRevision:1});
  assert.equal((await ledger.current(a)).status,'review_required');
 }finally{await db.terminate();await deleteApp(app)}
});
