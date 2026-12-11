import test from 'node:test';
import assert from 'node:assert/strict';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {preparePlanPreview} from '../core/plan-engine.mjs';
import {buildSelectedPlan} from '../runtime/plan-selection.mjs';
import {RuntimeAccountProfile} from '../runtime/account-profile.mjs';
import {RuntimeWorkoutAttendance,attendanceRef,attendanceSummary} from '../runtime/workout-attendance.mjs';
import {RuntimeMediaPublication} from '../runtime/media-publication.mjs';
import {digest,ownerKey} from '../runtime/runtime-contract.mjs';

assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'attendance-runtime');
const db=getFirestore(app,'attendance-runtime');
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,
 externalAiAccepted:false,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const exercise=(id,movement)=>({id,movement,difficulty:'beginner',equipment:[],restrictionTags:[],cues:['fixture'],
 reviewStatus:'approved',reviewer:'SYNTHETIC TEST ONLY',reviewedAt:'2026-12-10'});
const catalog={catalogVersion:'synthetic-attendance-only',releaseReady:true,exercises:[exercise('fixture-push','horizontal_push'),
 exercise('fixture-pull','horizontal_pull'),exercise('fixture-lower','hinge')]};
const prepare=input=>({...preparePlanPreview({...input,catalog,catalogAdapter:{validate:()=>true,eligible:()=>true}}),catalogDigest:digest(catalog)});
const selection=p=>({days:p.visits.map(offset=>({offset,pushExerciseId:'fixture-push',pullExerciseId:'fixture-pull',lowerExerciseId:'fixture-lower'}))});
const a='fixture-attendance-a',b='fixture-attendance-b',m='fixture-attendance-moderator';
const account=uid=>db.doc('runtimeAccounts/'+ownerKey(uid));
const planId='fixture-attendance-plan',first='2026-12-11';
let now=Date.parse(first+'T01:00:00Z');
const clock=()=>now;
const start=(sessionId='fixture-session-a',planDate=first)=>({sessionId,planId,planDate,participationConfirmed:true});
const reject=(p,code)=>assert.rejects(p,e=>e.code===code);
async function seedPlan(uid){
 const owner=ownerKey(uid),p=prepare({profile:{...profile,externalAiAccepted:true},startDate:first,visitOffsets:[0,2,4],activeSymptoms:false});
 const plan=buildSelectedPlan(p,selection(p),planId);
 await db.doc('runtimePlans/'+digest([owner,planId])).set({ownerKey:owner,planId,profileRevision:1,
  catalogVersion:p.catalogVersion,catalogDigest:p.catalogDigest,plan});
 await db.doc('runtimeActivePlans/'+owner).set({ownerKey:owner,planId});
}
test('owner-scoped sequence, time, dedup, pause and summary moderation/consent lifecycle',{timeout:120000},async()=>{
 try{
  const profiles=new RuntimeAccountProfile(db,{clock});
  const pub=new RuntimeMediaPublication(db,{objects:{get(){throw Error('No media access')}},verifyModerator:async uid=>uid===m,clock,attendanceEnabled:true});
  const ledger=new RuntimeWorkoutAttendance(db,{clock,prepare});
  for(const uid of [a,b,m])await profiles.save(uid,{profile,expectedRevision:0});
  await seedPlan(a);await seedPlan(b);
  await reject(ledger.start(a,start()),'challenge_consent_required');
  await pub.consent(a,{version:'v1',accepted:true,expectedRevision:1});
  await pub.consent(b,{version:'v1',accepted:true,expectedRevision:1});
  await ledger.consent(a,{version:'v1',accepted:true,expectedRevision:2});
  await ledger.consent(b,{version:'v1',accepted:true,expectedRevision:2});
  assert.equal((await ledger.week(a)).days.filter(x=>x.credited).length,0);
  await reject(ledger.start(a,{...start(),planId:'fixture-wrong-plan'}),'challenge_plan_changed');
  const canonical=new RuntimeWorkoutAttendance(db,{clock});
  await reject(canonical.start(a,start()),'challenge_plan_review_required');
  let state=await ledger.start(a,start());
  assert.equal(state.state,'warmup');
  assert.deepEqual(await ledger.start(a,start()),state);
  await reject(ledger.start(a,start('fixture-session-b')),'challenge_attempt_active');
  const request=(event,prior=state)=>({attemptId:prior.attemptId,expectedRevision:prior.revision,event});
  const act=async event=>{state=await ledger.advance(a,request(event));return state};
  await reject(ledger.advance(b,request('warmup')),'challenge_attempt_not_found');
  await reject(ledger.advance(a,request('complete')),'challenge_event_order');
  await act('warmup');await act('begin');
  await reject(ledger.advance(a,request('finish')),'challenge_event_order');
  await act('pause');assert.equal(state.completedSets,0);
  await reject(ledger.advance(a,request('finish')),'challenge_event_order');
  await act('begin');now+=2000;
  const firstFinish=request('finish');
  state=await ledger.advance(a,firstFinish);
  assert.deepEqual(await ledger.advance(a,firstFinish),state);assert.equal(state.completedSets,1);
  await reject(ledger.advance(a,request('begin')),'challenge_event_order');
  for(let i=1;i<6;i++){now+=90000;await act('begin');now+=2000;await act('finish')}
  assert.equal(state.completedSets,6);assert.equal(state.state,'cooldown');
  const complete=request('complete');state=await ledger.advance(a,complete);
  assert.equal(state.state,'complete');assert.deepEqual(await ledger.advance(a,complete),state);
  await reject(ledger.start(a,start('fixture-session-other')),'challenge_already_credited');
  const week=await ledger.week(a);assert.equal(week.goal,3);assert.equal(week.days.filter(x=>x.credited).length,1);
  assert.equal(week.days.find(x=>x.credited).date,first);
  assert.equal((await ledger.week(b)).days.filter(x=>x.credited).length,0);
  const receipt=(await attendanceRef(db,ownerKey(a),first).get()).data();
  assert.equal(receipt.sets,6);assert.equal(receipt.credited,true);assert.equal(Object.hasOwn(receipt,'weight'),false);
  const input={requestKey:'fixture-summary-first',date:first,publicConsent:true};
  await reject(pub.submitSummary(b,input),'attendance_not_found');
  await reject(pub.submitSummary(a,{...input,publicConsent:false}),'invalid_publication');
  await reject(pub.submitSummary(a,{...input,caption:'forged'}),'invalid_publication');
  const post=await pub.submitSummary(a,input);assert.equal(post.state,'pending_review');
  assert.equal((await pub.submitSummary(a,input)).replay,true);
  await reject(pub.submitSummary(a,{...input,requestKey:'fixture-summary-second'}),'attendance_already_shared');
  await reject(pub.read(b,post.id),'publication_not_found');
  const detail=await pub.reviewRead(m,post.id);
  assert.equal(detail.attendanceSummary,true);assert.equal(detail.caption,attendanceSummary());assert.equal(detail.hasImage,false);
  await pub.review(m,{postId:post.id,expectedRevision:1,decision:'approve'});
  const visible=await pub.read(b,post.id);
  assert.equal(visible.attendanceSummary,true);
  assert.deepEqual(Object.keys(visible).sort(),['id','caption','revision','createdAt','hasImage','mine','cheers','cheered','attendanceSummary'].sort());
  const plain=await pub.submit(a,{requestKey:'fixture-plain-imitator',photoId:null,photoRevision:null,caption:attendanceSummary(),publicConsent:true});
  await pub.review(m,{postId:plain.id,expectedRevision:1,decision:'approve'});
  assert.equal(Object.hasOwn(await pub.read(b,plain.id),'attendanceSummary'),false);
  const revoked=await ledger.consent(a,{version:'v1',accepted:false,expectedRevision:3});
  assert.equal(revoked.consent,false);
  await reject(pub.read(b,post.id),'publication_not_found');
  await ledger.consent(a,{version:'v1',accepted:true,expectedRevision:4});
  assert.equal((await ledger.week(a)).days.filter(x=>x.credited).length,0);
  await reject(pub.read(b,post.id),'publication_not_found');
  await reject(pub.submitSummary(a,input),'attendance_not_found');
  const mine=(await pub.mine(a,{cursor:null,limit:10})).items.find(x=>x.id===post.id);
  assert.equal(mine.sourceReady,false);assert.equal(mine.caption,'');assert.equal(Object.hasOwn(mine,'attendanceSummary'),false);
  await pub.withdraw(a,{postId:post.id,expectedRevision:2});
  now=Date.parse('2026-12-13T01:00:00Z');
  const canceled=await ledger.start(a,start('fixture-session-sunday','2026-12-13'));
  const closed=await ledger.advance(a,{attemptId:canceled.attemptId,expectedRevision:1,event:'cancel'});
  assert.equal(closed.state,'canceled');
  assert.equal((await ledger.week(a)).days.filter(x=>x.credited).length,0);
  const attempt=await ledger.start(b,start('fixture-session-sunday-b','2026-12-13'));
  await profiles.save(b,{profile:{...profile,healthDataAccepted:false},expectedRevision:1});
  assert.equal((await account(b).get()).data().challengeConsent,false);
  await reject(ledger.advance(b,{attemptId:attempt.attemptId,expectedRevision:1,event:'warmup'}),'challenge_consent_required');
 }finally{await db.terminate();await deleteApp(app)}
});
