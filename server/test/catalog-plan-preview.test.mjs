import test from 'node:test';
import assert from 'node:assert/strict';
import { loadCatalog,validateCatalog,eligibleForPlan } from '../../catalog/catalog.mjs';
import { previewFromCanonicalCatalog,DemoPlanPreviewStore } from '../core/catalog-plan-preview.mjs';
import { createPlanPreview } from '../core/plan-engine.mjs';
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const input={profile,startDate:'2026-12-09',visitOffsets:[0,2,4],activeSymptoms:false};
const env={GCLOUD_PROJECT:'demo-fit-partner-fp05',FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080',FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'};
test('canonical catalog has draft gate and cannot create a plan',()=>{
  const c=loadCatalog();
  assert.equal(validateCatalog(c),true);
  assert.equal(c.releaseReady,false);
  assert.ok(c.exercises.length>=50);
  assert.throws(()=>previewFromCanonicalCatalog(input),e=>e.code==='reviewed_catalog_required');
});
test('actual catalog validator/eligibility work with entirely synthetic reviewed fixtures',()=>{
  const c={schemaVersion:1,catalogVersion:'synthetic-test',releaseReady:true,restrictions:['wrist'],sources:[{id:'fixture'}],exercises:Array.from({length:50},(_,i)=>({
    id:'fixture-'+i,name:'Synthetic '+i,aliases:[],movement:['horizontal_push','horizontal_pull','squat'][i%3],
    muscles:['fixture-muscle'],equipment:i===49?['barbell']:[],difficulty:'beginner',cues:['synthetic cue'],breathing:'synthetic breath',warnings:['synthetic warning'],restrictionTags:['wrist'],substituteIds:[],sourceRefs:['fixture'],reviewStatus:'approved',reviewer:'SYNTHETIC TEST ONLY',reviewedAt:'2026-12-09'
  }))};
  assert.equal(validateCatalog(c),true);
  const p=createPlanPreview({...input,catalog:c,catalogAdapter:{validate:validateCatalog,eligible:eligibleForPlan}});
  assert.equal(p.previewOnly,true);
  assert.deepEqual(p.plan.days.flatMap((d,i)=>d.type==='workout'?[i]:[]),[0,2,4]);
  assert.ok(p.plan.days.flatMap(d=>d.exercises).every(e=>e.exerciseId.startsWith('fixture-')&&e.exerciseId!=='fixture-49'));
  assert.throws(()=>createPlanPreview({...input,profile:{...profile,restrictions:['wrist']},catalog:c,catalogAdapter:{validate:validateCatalog,eligible:eligibleForPlan}}),e=>e.code==='insufficient_eligible_exercises');
});
test('draft or unauthorized input never writes a record',async()=>{
  let writes=0;
  const db={doc:()=>({}),runTransaction:async()=>{writes++;throw Error('must not write');}};
  const s=new DemoPlanPreviewStore(db,{env});
  await assert.rejects(s.generate('', 'fixture_request_1',input),e=>e.code==='unauthenticated');
  await assert.rejects(s.generate('fixture-uid','fixture_request_1',{...input,catalog:{releaseReady:true}}),e=>e.code==='unexpected_plan_field');
  await assert.rejects(s.generate('fixture-uid','fixture_request_1',input),e=>e.code==='reviewed_catalog_required');
  assert.equal(writes,0);
});
