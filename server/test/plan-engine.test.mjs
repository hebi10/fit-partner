import test from 'node:test';
import assert from 'node:assert/strict';
import {preparePlanPreview,generateSyntheticCandidate,validatePreviewCandidate,createPlanPreview} from '../core/plan-engine.mjs';
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,heightCm:'175',weightKg:'70',goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:['dumbbell'],restrictions:[],timezone:'Asia/Seoul'};
const e=(id,movement,fields={})=>({id,movement,difficulty:'beginner',equipment:[],restrictionTags:['wrist'],cues:['fixture'],reviewStatus:'approved',reviewer:'SYNTHETIC TEST ONLY',reviewedAt:'2026-12-09',...fields});
const catalog={catalogVersion:'synthetic-only',releaseReady:true,exercises:[
 e('fixture-push','horizontal_push'),e('fixture-pull','horizontal_pull'),e('fixture-squat','squat'),
 e('fixture-push-2','vertical_push',{equipment:['dumbbell']}),e('fixture-advanced','hinge',{difficulty:'advanced'}),
 e('fixture-missing-gear','horizontal_pull',{equipment:['barbell']}),e('fixture-timed','core_brace')]};
const adapter={validate:()=>true,eligible:()=>true}; // synthetic adapter; canonical FP-06 integration follows
const args=(extra={})=>({profile,catalog,catalogAdapter:adapter,startDate:'2026-12-30',visitOffsets:[0,2,4],activeSymptoms:false,...extra});
const code=(fn,expected)=>assert.throws(fn,e=>e.code===expected);
test('seven days span month/year boundary and preserve exact selected visit days',()=>{
 const result=createPlanPreview(args());
 assert.equal(result.previewOnly,true);assert.equal(result.source,'synthetic');
 assert.equal(result.plan.days.length,7);assert.equal(result.plan.days[6].date,'2027-01-05');
 assert.deepEqual(result.plan.days.flatMap((d,i)=>d.type==='workout'?[i]:[]),[0,2,4]);
 assert.ok(result.plan.days.filter(d=>d.type==='rest').every(d=>d.exercises.length===0));
 const four=createPlanPreview(args({profile:{...profile,weeklyDays:4},visitOffsets:[0,1,3,5]}));
 assert.equal(four.plan.days.filter(d=>d.type==='workout').length,4);
});
test('draft or unreviewed catalog, unsafe symptoms and missing consent fail closed',()=>{
 code(()=>createPlanPreview(args({catalog:{...catalog,releaseReady:false}})),'reviewed_catalog_required');
 code(()=>createPlanPreview(args({catalog:{...catalog,exercises:[...catalog.exercises,e('pending','hinge',{reviewStatus:'pending'})]}})),'reviewed_catalog_required');
 for(const activeSymptoms of [null,true,undefined])code(()=>createPlanPreview(args({activeSymptoms})),'safety_check_required');
 code(()=>createPlanPreview(args({profile:{...profile,externalAiAccepted:false}})),'ai_consent_required');
});
test('equipment, level, movement and restrictions are independently filtered',()=>{
 const p=preparePlanPreview(args());
 assert.ok(!p.exercises.some(e=>['fixture-missing-gear','fixture-advanced','fixture-timed'].includes(e.id)));
 code(()=>preparePlanPreview(args({profile:{...profile,restrictions:['wrist']}})),'insufficient_eligible_exercises');
 code(()=>preparePlanPreview(args({catalogAdapter:{validate:()=>true,eligible:()=>false}})),'insufficient_eligible_exercises');
});
test('invalid dates and visit selections rejected',()=>{
 for(const visitOffsets of [[0,0,2],[0,2,7],[0,2],[0,2,3.5]])code(()=>preparePlanPreview(args({visitOffsets})),'invalid_visit_schedule');
 code(()=>preparePlanPreview(args({startDate:'2026-02-30'})),'invalid_start_date');
});
test('minimal provider input excludes identity, measurements and health detail',()=>{
 const p=preparePlanPreview(args());
 assert.deepEqual(Object.keys(p.input).sort(),['allowedExerciseIds','experience','goal','schemaVersion','weeklyDays'].sort());
 assert.equal(JSON.stringify(p.input).includes('175'),false);
});
test('generated preview is stable and does not activate a trial or call provider',()=>{
 const a=createPlanPreview(args()),b=createPlanPreview(args());
 assert.deepEqual(a,b);assert.equal(a.trialActivated,undefined);assert.equal(a.entitlement,undefined);
});
test('malformed provider output, unscheduled days, unknown cues and unreviewed free text rejected',()=>{
 const p=preparePlanPreview(args());const candidate=()=>generateSyntheticCandidate(p);
 let q=candidate();q.days[0].exercises[0].exerciseId='unknown';code(()=>validatePreviewCandidate(p,q),'invalid_exercise_id');
 q=candidate();q.days[0].exercises[0].cueIds=['unknown'];code(()=>validatePreviewCandidate(p,q),'invalid_exercise_limits');
 q=candidate();q.days[1].type='workout';q.days[1].exercises=q.days[0].exercises;q.days[0].type='rest';q.days[0].exercises=[];code(()=>validatePreviewCandidate(p,q),'visit_schedule_mismatch');
 q=candidate();q.rationale='unreviewed text';code(()=>validatePreviewCandidate(p,q),'unreviewed_output_text');
 q=candidate();q.days[0].exercises[0].targetRpe=8;code(()=>validatePreviewCandidate(p,q),'preview_load_limit');
});
