import test from 'node:test';
import assert from 'node:assert/strict';
import {preparePlanPreview} from '../core/plan-engine.mjs';
import {digest} from '../runtime/runtime-contract.mjs';
import {prepareRuntimePlan,buildSelectedPlan,validateSelection} from '../runtime/plan-selection.mjs';
import {planRequest,parsePlanResponse,createOpenAiPlanProvider} from '../runtime/openai-plan.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';

const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,
 externalAiAccepted:true,heightCm:'175',weightKg:'70',goal:'fitness',experience:'beginner',weeklyDays:3,
 equipmentIds:['dumbbell'],restrictions:['knee'],timezone:'Asia/Seoul'};
const e=(id,movement)=>({id,movement,difficulty:'beginner',equipment:[],restrictionTags:[],cues:['fixture'],
 reviewStatus:'approved',reviewer:'SYNTHETIC TEST ONLY',reviewedAt:'2026-12-09'});
const catalog={catalogVersion:'synthetic-only',releaseReady:true,exercises:[
 e('fixture-push','horizontal_push'),e('fixture-pull','horizontal_pull'),e('fixture-lower','hinge')]};
const input={profile,startDate:'2026-12-30',visitOffsets:[0,2,4],activeSymptoms:false};
const prepared={...preparePlanPreview({...input,catalog,catalogAdapter:{validate:()=>true,eligible:()=>true}}),catalogDigest:digest(catalog)};
const selection={days:[0,2,4].map(offset=>({offset,pushExerciseId:'fixture-push',pullExerciseId:'fixture-pull',lowerExerciseId:'fixture-lower'}))};
const pricing={version:'fixture-v1',model:'fixture-model',inputMilliKrwPerMillion:1000000,outputMilliKrwPerMillion:2000000,
 inputCeiling:2048,outputLimit:1024,globalMonthlyBudgetMilliKrw:100000};
const raw=(s=selection)=>({model:pricing.model,status:'completed',usage:{input_tokens:100,output_tokens:20},
 output:[{type:'message',role:'assistant',content:[{type:'output_text',text:JSON.stringify(s)}]}]});

test('canonical pending review blocks all runtime plan preparation',()=>{
 assert.throws(()=>prepareRuntimePlan(input),e=>e.code==='reviewed_catalog_required');
});
test('provider request is minimized, typed, pinned and never includes health measurements',()=>{
 const r=planRequest(pricing,prepared),body=JSON.parse(r.input[1].content);
 assert.deepEqual(body,{goal:'fitness',experience:'beginner',visitOffsets:[0,2,4],pushExerciseIds:['fixture-push'],
  pullExerciseIds:['fixture-pull'],lowerExerciseIds:['fixture-lower']});
 assert.equal(r.store,false);assert.equal(r.stream,false);assert.equal(r.text.format.strict,true);
 for(const key of ['heightCm','weightKg','timezone','restrictions','account','uid','apiKey'])assert.equal(Object.hasOwn(body,key),false);
 assert.equal(r.max_output_tokens,1024);
});
test('only exact visit offsets and group IDs; fixed workload and year boundary',()=>{
 const p=buildSelectedPlan(prepared,selection,'fixture-plan-one');
 assert.equal(p.days.length,7);assert.equal(p.days[6].date,'2027-01-05');
 assert.deepEqual(p.days.flatMap((d,i)=>d.type==='workout'?[i]:[]),[0,2,4]);
 for(const d of p.days.filter(x=>x.type==='workout'))for(const x of d.exercises){
  assert.equal(x.sets,2);assert.deepEqual(x.repRange,[8,10]);assert.equal(x.restSec,90);assert.equal(x.targetRpe,5);
 }
 for(const invalid of [
  {days:selection.days.slice(1)},
  {days:selection.days.map((d,i)=>i===0?{...d,offset:1}:d)},
  {days:selection.days.map((d,i)=>i===0?{...d,pushExerciseId:'fixture-pull'}:d)},
  {days:selection.days.map((d,i)=>i===0?{...d,sets:10}:d)},
  {...selection,advice:'unreviewed text'}
 ])assert.throws(()=>validateSelection(prepared,invalid),e=>e.code==='invalid_plan_selection');
});
test('refusals and invalid model output retain known usage but cannot return a plan',()=>{
 for(const x of [raw({days:[]}),{...raw(),status:'incomplete'},
  {...raw(),output:[{type:'message',role:'assistant',content:[{type:'refusal',refusal:'fixture'}]}]}]){
  const r=parsePlanResponse(x,pricing,prepared);assert.equal(r.selection,null);assert.deepEqual(r.usage,{inputTokens:100,outputTokens:20});
 }
 assert.throws(()=>parsePlanResponse({...raw(),model:'unreviewed'},pricing,prepared),e=>e.code==='provider_usage_unknown');
 assert.deepEqual(parsePlanResponse(raw(),pricing,prepared).selection,selection);
});
test('actual Responses transport shape, no store, no redirect and no automatic retry',async()=>{
 let calls=0;
 const p=createOpenAiPlanProvider({enabled:true,pricing,getApiKey:async()=> 'fixture-secret-not-real',
  transport:async(url,o)=>{calls++;assert.equal(url,'https://api.openai.com/v1/responses');assert.equal(o.redirect,'error');
   assert.equal(o.method,'POST');assert.equal(JSON.parse(o.body).store,false);
   return new Response(JSON.stringify(raw()));}});
 assert.deepEqual((await p(prepared,pricing)).selection,selection);
 await assert.rejects(p(prepared,{...pricing,version:'changed'}),e=>e.code==='pricing_changed');
 assert.equal(calls,1);
 const failed=createOpenAiPlanProvider({enabled:true,pricing,getApiKey:async()=> 'fixture-secret-not-real',
  transport:async()=>{calls++;throw Error('private failure detail')}});
 await assert.rejects(failed(prepared,pricing),e=>e.code==='provider_result_unknown'&&!e.message.includes('private'));
 assert.equal(calls,2);
});
test('runtime route defaults off and plan provider needs explicit feature, profile and shared cap',async()=>{
 const dependencies={auth:{verifyIdToken:async()=>({uid:'fixture-user'})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},
  allowedAppIds:['fixture-app'],db:{doc(){throw Error('Unexpected DB read')},runTransaction(){throw Error('Unexpected DB write')}}};
 const disabled=createRuntime(dependencies);
 await assert.rejects(disabled({method:'POST',path:'/v1/ai/plan'}),e=>e.code==='plan_runtime_disabled');
 await assert.rejects(disabled({method:'GET',path:'/v1/plans/current'}),e=>e.code==='plan_runtime_disabled');
 assert.throws(()=>createRuntime({...dependencies,features:{planGeneration:true}}),e=>e.code==='profile_runtime_disabled');
 assert.throws(()=>createRuntime({...dependencies,features:{profile:true,planGeneration:true,reportSelection:true},
  pricing,planPricing:{...pricing,globalMonthlyBudgetMilliKrw:1}}),e=>e.code==='shared_ai_budget_required');
});
