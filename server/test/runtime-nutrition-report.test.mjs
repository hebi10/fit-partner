import test from 'node:test';
import assert from 'node:assert/strict';
import {normalizeMealFood,mealTextRequest,createOpenAiMealTextProvider} from '../runtime/openai-meal-text.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
const pricing={version:'fixture-v1',model:'fixture-model',inputMilliKrwPerMillion:1_000_000,outputMilliKrwPerMillion:2_000_000,inputCeiling:2048,outputLimit:512,globalMonthlyBudgetMilliKrw:100000};
const food={foodName:'합성 닭가슴살',amountGrams:150};
const result={status:'estimated',kcalMin:180,kcalMax:260,proteinMinG:30,proteinMaxG:40,carbMinG:0,carbMaxG:5,fatMinG:3,fatMaxG:10};
const response=(value=result)=>({model:pricing.model,status:'completed',usage:{input_tokens:100,output_tokens:20},
 output:[{type:'message',role:'assistant',content:[{type:'output_text',text:JSON.stringify(value)}]}]});

test('text meal request contains only food name and portion, and validates bounded input',()=>{
 assert.deepEqual(normalizeMealFood({foodName:' '+food.foodName+' ',amountGrams:150}),food);
 for(const v of [{...food,uid:'unexpected'},{...food,amountGrams:0},{...food,amountGrams:2001},{...food,foodName:'fixture@example.invalid'},
  {...food,foodName:'a\nb'},{...food,foodName:'123'},{...food,foodName:'a'.repeat(81)}])
  assert.throws(()=>normalizeMealFood(v),e=>e.code==='invalid_food_input');
 const r=mealTextRequest(pricing,food);
 assert.deepEqual(JSON.parse(r.input[1].content),food);
 assert.equal(r.store,false);assert.equal(r.text.format.strict,true);assert.equal(r.max_output_tokens,512);
});
test('meal provider returns only bounded ranges and accounts for invalid known output',async()=>{
 let calls=0,raw=response();
 const p=createOpenAiMealTextProvider({enabled:true,pricing,getApiKey:async()=> 'fixture-secret-not-real',
  transport:async(url,opts)=>{calls++;assert.equal(url,'https://api.openai.com/v1/responses');assert.equal(opts.redirect,'error');
   assert.deepEqual(JSON.parse(JSON.parse(opts.body).input[1].content),food);
   return new Response(JSON.stringify(raw));}});
 const out=await p(food,pricing);
 assert.deepEqual(out.estimate,{...result,estimated:true,requiresUserConfirmation:true});
 for(const v of [{...result,kcalMax:9000},{...result,kcalMin:260},{...result,advice:'unsafe'}]){
  raw=response(v);const invalid=await p(food,pricing);assert.equal(invalid.estimate,null);assert.equal(invalid.usage.inputTokens,100);
 }
 await assert.rejects(p(food,{...pricing,version:'changed'}),e=>e.code==='pricing_changed');
 assert.equal(calls,4);
});
test('both endpoints are disabled without reviewed feature configuration',async()=>{
 const deps={auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},
  allowedAppIds:['fixture-app'],db:{doc(){throw Error('Unexpected DB access')},runTransaction(){throw Error('Unexpected DB access')}}};
 const h=createRuntime(deps);
 await assert.rejects(h({method:'POST',path:'/v1/ai/meal-text'}),e=>e.code==='meal_text_disabled');
 await assert.rejects(h({method:'POST',path:'/v1/ai/local-report'}),e=>e.code==='profile_runtime_disabled');
 assert.throws(()=>createRuntime({...deps,features:{mealText:true}}),e=>e.code==='profile_runtime_disabled');
 assert.throws(()=>createRuntime({...deps,features:{profile:true,mealText:true,reportSelection:true},
  pricing,mealTextPricing:{...pricing,globalMonthlyBudgetMilliKrw:1}}),e=>e.code==='shared_ai_budget_required');
});
