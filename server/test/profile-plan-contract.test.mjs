import test from 'node:test';
import assert from 'node:assert/strict';
import {validateProfile,minimalPlanInput} from '../core/profile-contract.mjs';
import {DemoProfileStore,createProfileHandler} from '../core/profile-demo-store.mjs';
import {validatePlanResult,validateCoachResult} from '../core/plan-contract.mjs';

const env={GCLOUD_PROJECT:'demo-fit-partner-fp05',FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080',FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'};
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,heightCm:'175.00',weightKg:'72.50',goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:['dumbbell','bench'],restrictions:[],timezone:'Asia/Seoul'};
const throwsCode=(fn,code)=>assert.throws(fn,e=>e.code===code);
function fakeDb(){
  const data=new Map();let queue=Promise.resolve();
  const ref=path=>({path,get:async()=>snapshot(path)});
  const snapshot=path=>({exists:data.has(path),data:()=>structuredClone(data.get(path))});
  return {doc:ref,runTransaction(fn){const p=queue.then(async()=>{const writes=[];const r=await fn({get:async r=>snapshot(r.path),set:(r,v)=>writes.push([r.path,structuredClone(v)])});writes.forEach(([k,v])=>data.set(k,v));return r;});queue=p.catch(()=>{});return p;}};
}
test('profile schema rejects client UID, entitlement, age/consent and invalid measurements',()=>{
  assert.equal(validateProfile(profile).heightCm,'175');
  for(const fields of [{uid:'other'},{entitlement:'paid'},{revision:4}])throwsCode(()=>validateProfile({...profile,...fields}),'unexpected_profile_field');
  throwsCode(()=>validateProfile({...profile,adultConfirmed:false}),'required_consent');
  throwsCode(()=>validateProfile({...profile,weightKg:'NaN'}),'invalid_measurement');
  throwsCode(()=>validateProfile({...profile,weeklyDays:5}),'invalid_training_profile');
  throwsCode(()=>validateProfile({...profile,timezone:'invalid/timezone'}),'invalid_timezone');
});
test('health data requires explicit consent; AI payload excludes sensitive fields',()=>{
  throwsCode(()=>validateProfile({...profile,healthDataAccepted:false}),'health_consent_required');
  const p=minimalPlanInput(profile,['exercise-a']);
  assert.deepEqual(Object.keys(p).sort(),['allowedExerciseIds','experience','goal','schemaVersion','weeklyDays'].sort());
  throwsCode(()=>minimalPlanInput({...profile,externalAiAccepted:false},['exercise-a']),'ai_consent_required');
  throwsCode(()=>minimalPlanInput(profile,[]),'reviewed_catalog_required');
});
test('profile store isolates UID and revision, withdrawal replaces sensitive fields',async()=>{
  const db=fakeDb(),store=new DemoProfileStore(db,{env,clock:()=>10});
  assert.deepEqual(await store.get('alice'),{revision:0,profile:null});
  assert.equal((await store.save('alice',profile,0)).revision,1);
  assert.equal((await store.get('bob')).profile,null);
  await assert.rejects(store.save('alice',profile,0),e=>e.code==='profile_revision_conflict');
  const withdrawn={...profile,healthDataAccepted:false,externalAiAccepted:false,heightCm:null,weightKg:null,restrictions:[]};
  assert.equal((await store.save('alice',withdrawn,1)).aiConsent,false);
  const p=await new DemoProfileStore(db,{env}).get('alice');
  assert.equal(p.revision,2);assert.equal(p.profile.heightCm,null);assert.equal(p.profile.weightKg,null);
});
test('profile handler uses verified UID, not request body',async()=>{
  const store=new DemoProfileStore(fakeDb(),{env});
  const h=createProfileHandler({verifyIdentity:async headers=>{assert.equal(headers.authorization,'fixture');return 'alice';},store});
  const call=body=>h({method:'POST',path:'/v1/profile',headers:{authorization:'fixture'},body});
  await assert.rejects(call({profile,expectedRevision:0,uid:'other'}),e=>e.code==='unexpected_body_field');
  assert.equal((await call({profile,expectedRevision:0})).revision,1);
  assert.equal((await h({method:'GET',path:'/v1/profile',headers:{authorization:'fixture'}})).revision,1);
});
const ctx={startDate:'2026-12-09',weeklyDays:3,catalogReleaseReady:true,eligibleExercises:[{id:'exercise-a',reviewed:true,cueIds:['exercise-a:cue:1']}]};
const exercise={exerciseId:'exercise-a',sets:2,repRange:[8,10],restSec:90,cueIds:['exercise-a:cue:1'],targetRpe:6};
const plan=()=>({schemaVersion:1,planId:'fixture-plan',days:Array.from({length:7},(_,i)=>({date:'2026-12-'+String(9+i).padStart(2,'0'),type:[0,2,4].includes(i)?'workout':'rest',exercises:[0,2,4].includes(i)?[structuredClone(exercise)]:[]})),warnings:[],rationale:'Synthetic test only'});
test('exact seven days and reviewed eligible exercise IDs',()=>{
  assert.deepEqual(validatePlanResult(plan(),ctx),plan());
  throwsCode(()=>validatePlanResult(plan(),{...ctx,catalogReleaseReady:false}),'reviewed_catalog_required');
  const p=plan();p.days[0].exercises[0].exerciseId='unknown';throwsCode(()=>validatePlanResult(p,ctx),'invalid_exercise_id');
  const q=plan();q.days[3].date='2026-12-19';throwsCode(()=>validatePlanResult(q,ctx),'invalid_day');
});
test('limits, unknown cues, duplicate exercises and wrong workout count fail closed',()=>{
  for(const fields of [{sets:99},{targetRpe:10},{restSec:0},{repRange:[20,2]},{cueIds:['unknown']}]){const p=plan();Object.assign(p.days[0].exercises[0],fields);throwsCode(()=>validatePlanResult(p,ctx),'invalid_exercise_limits');}
  const p=plan();p.days[0].exercises.push(exercise);throwsCode(()=>validatePlanResult(p,ctx),'invalid_exercise_id');
  const q=plan();q.days[0].type='rest';q.days[0].exercises=[];throwsCode(()=>validatePlanResult(q,ctx),'invalid_workout_day_count');
});
test('coach responses need independent semantic review and never continue with symptoms',()=>{
  const response={safetyStatus:'normal',message:'Synthetic'};
  throwsCode(()=>validateCoachResult(response,{activeSymptoms:true,semanticReview:'approved'}),'unsafe_continuation');
  throwsCode(()=>validateCoachResult(response,{activeSymptoms:false,semanticReview:'pending'}),'semantic_review_required');
  assert.equal(validateCoachResult({safetyStatus:'stop',message:'운동을 중단하세요.'},{activeSymptoms:true,semanticReview:'approved'}).safetyStatus,'stop');
});
