import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {FirebaseDemoLedger,DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {DemoProfileStore} from '../core/profile-demo-store.mjs';
import {DemoTrialPlanService} from '../core/demo-trial-plan.mjs';
import {createPlanPreview} from '../core/plan-engine.mjs';
import {validateCatalog,eligibleForPlan} from '../../catalog/catalog.mjs';
import {TRIAL_MS} from '../core/policy.mjs';

assertDemoEnvironment();
test('isolated Firestore: canonical draft blocks, synthetic trial commits atomically once', {timeout:90000}, async()=>{
 const app=initializeApp({projectId:DEMO_PROJECT},'trial-plan-transaction');
 const db=getFirestore(app);
 const now=Date.parse('2026-12-09T00:00:00Z');
 const options={clock:()=>now,globalMonthlyBudgetMilliKrw:100000000};
 const uid='fixture-trial-atomic-a';
 const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
 const input={expectedProfileRevision:1,startDate:'2026-12-09',visitOffsets:[0,2,4],activeSymptoms:false,trialConsent:true};
 const catalog={schemaVersion:1,catalogVersion:'synthetic-only',releaseReady:true,restrictions:['wrist'],sources:[{id:'fixture'}],exercises:Array.from({length:50},(_,i)=>({id:'fixture-'+i,name:'Synthetic '+i,aliases:[],movement:['horizontal_push','horizontal_pull','squat'][i%3],muscles:['fixture'],equipment:[],difficulty:'beginner',cues:['fixture'],breathing:'fixture',warnings:['fixture'],restrictionTags:['wrist'],substituteIds:[],sourceRefs:['fixture'],reviewStatus:'approved',reviewer:'SYNTHETIC TEST ONLY',reviewedAt:'2026-12-09'}))};
 const fixtureGenerator=args=>createPlanPreview({...args,catalog,catalogAdapter:{validate:validateCatalog,eligible:eligibleForPlan}});
 const hash=s=>createHash('sha256').update(s).digest('hex');
 const plan=db.doc('internalTrialPlans/'+hash(uid));
 const ledger=new FirebaseDemoLedger(db,options);
 const profiles=new DemoProfileStore(db,{clock:()=>now});
 try{
  await profiles.save(uid,profile,0);
  await ledger.seedVerifiedUserForTest(uid,{accountActive:true,adult:true,aiConsent:true,consentVersion:'v1',state:'trial_eligible'});
  await assert.rejects(new DemoTrialPlanService(db,options).start(uid,'fixture_trial_001',input),e=>e.code==='reviewed_catalog_required');
  assert.equal((await plan.get()).exists,false);
  assert.equal((await ledger.readStateForTest(uid)).state,'trial_eligible');
  const service=new DemoTrialPlanService(db,{...options,fixtureGenerator});
  await assert.rejects(service.start(uid,'fixture_trial_001',{...input,trialConsent:false}),e=>e.code==='explicit_trial_consent_required');
  const a=await Promise.all([service.start(uid,'fixture_trial_001',input),service.start(uid,'fixture_trial_001',input)]);
  assert.equal(a.filter(v=>v.replay).length,1);
  assert.equal(a[0].trialExpiresAt,now+TRIAL_MS);
  assert.equal(a[0].planId,a[1].planId);
  assert.equal((await plan.get()).data().planId,a[0].planId);
  const state=await ledger.readStateForTest(uid);
  assert.equal(state.trialEverUsed,true);assert.equal(state.planId,a[0].planId);
  await assert.rejects(service.start(uid,'fixture_trial_002',input),e=>e.code==='trial_ineligible');
  await assert.rejects(service.start(uid,'fixture_trial_001',{...input,visitOffsets:[0,2,5]}),e=>e.code==='idempotency_conflict');
  await profiles.save(uid,{...profile,externalAiAccepted:false},1);
  await assert.rejects(service.start(uid,'fixture_trial_001',{...input,expectedProfileRevision:2}),e=>e.code==='ai_consent_required');
 }finally{await db.terminate();await deleteApp(app);}
});
