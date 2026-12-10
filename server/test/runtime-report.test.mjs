import test from 'node:test';
import assert from 'node:assert/strict';
import {createOpenAiReportProvider,parseReportResponse,reportRequest} from '../runtime/openai-report.mjs';
import {digest,ownerKey,readAccess,estimatedCost,validatePricing,normalizeFactIds,periodKey} from '../runtime/runtime-contract.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
import {TRIAL_MS} from '../core/policy.mjs';
const now=Date.parse('2026-12-10T00:00:00Z');
const pricing={version:'test-v1',model:'fixture-model',inputMilliKrwPerMillion:1_000_000,outputMilliKrwPerMillion:2_000_000,inputCeiling:2048,outputLimit:128,globalMonthlyBudgetMilliKrw:100_000};
const billing={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly'};
const uid='fixture-user-a',owner=ownerKey(uid);
const consent={ownerKey:owner,revision:1,active:true,adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,consentVersion:'v1'};
const trial={...consent,trial:{everUsed:true,planId:'fixture-plan',startedAt:now-1000,expiresAt:now-1000+TRIAL_MS}};
const body=(ids=['sleep'])=>({model:pricing.model,status:'completed',usage:{input_tokens:100,output_tokens:20},output:[{type:'message',role:'assistant',content:[{type:'output_text',text:JSON.stringify({factIds:ids})}]}]});
test('explicit pricing and conservative cost; no implicit model or rate',()=>{
 assert.equal(estimatedCost(validatePricing(pricing),100,20),140);
 assert.throws(()=>validatePricing({...pricing,model:''}),e=>e.code==='reviewed_pricing_required');
 assert.throws(()=>createOpenAiReportProvider({pricing,getApiKey:async()=>''}),e=>e.code==='ai_provider_disabled');
 assert.throws(()=>normalizeFactIds(['sleep','unknown']),e=>e.code==='invalid_report_facts');
 assert.throws(()=>periodKey('day:2026-02-30'),e=>e.code==='invalid_report_period');
});
test('auth consent and entitlement are server-derived, no fallback after paid status',()=>{
 assert.equal(readAccess(trial,owner,now,billing).tier,'trial');
 assert.throws(()=>readAccess({...trial,externalAiAccepted:false},owner,now,billing),e=>e.code==='consent_or_account_required');
 assert.throws(()=>readAccess(trial,owner,now+TRIAL_MS,billing),e=>e.code==='entitlement_required');
 assert.throws(()=>readAccess({...trial,everPurchased:true},owner,now,billing),e=>e.code==='billing_reverification_required');
});
test('Responses API sends only fixed facts, structured output, no store and no redirects',async()=>{
 let calls=0;
 const generate=createOpenAiReportProvider({enabled:true,pricing,getApiKey:async()=> 'fixture-secret-not-real',
   transport:async(url,opts)=>{
    calls++;
    assert.equal(url,'https://api.openai.com/v1/responses');assert.equal(opts.method,'POST');assert.equal(opts.redirect,'error');
    assert.equal(opts.headers.authorization,'Bearer fixture-secret-not-real');
    const r=JSON.parse(opts.body);
    assert.equal(r.store,false);assert.equal(r.max_output_tokens,128);
    assert.deepEqual(JSON.parse(r.input[1].content),{availableFactIds:['sleep','safety']});
    assert.equal(r.text.format.strict,true);
    return new Response(JSON.stringify(body()));
   }});
 const r=await generate(['sleep','safety'],pricing);
 assert.deepEqual(r.factIds,['sleep','safety']);assert.deepEqual(r.usage,{inputTokens:100,outputTokens:20});
 await assert.rejects(generate(['sleep'],{...pricing,version:'changed'}),e=>e.code==='pricing_changed');
 assert.equal(calls,1);
});
test('refusal and malformed or injected facts retain known usage but return no explanation',()=>{
 for(const r of [body(['invalid']),body(['sleep','sleep']),{...body(),status:'incomplete'},{...body(),output:[{type:'message',role:'assistant',content:[{type:'refusal',refusal:'not available'}]}]}]){
   const out=parseReportResponse(r,pricing,['sleep']);assert.equal(out.factIds,null);assert.equal(out.usage.inputTokens,100);
 }
 assert.throws(()=>parseReportResponse({...body(),model:'wrong'},pricing,['sleep']),e=>e.code==='provider_usage_unknown');
});
test('provider failure sanitizes errors and never auto-retries',async()=>{
 let calls=0;
 const p=createOpenAiReportProvider({enabled:true,pricing,getApiKey:async()=> 'fixture-secret-not-real',
   transport:async()=>{calls++;throw Error('sensitive provider detail')}});
 await assert.rejects(p(['sleep'],pricing),e=>e.code==='provider_result_unknown'&&!e.message.includes('sensitive'));
 assert.equal(calls,1);
});
test('runtime disabled by default, even with valid auth adapter',async()=>{
 const h=createRuntime({auth:{verifyIdToken:async()=>({uid})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app'],db:{doc(){throw Error('No DB read')},runTransaction(){throw Error('No DB write')}}});
 await assert.rejects(h({path:'/v1/ai/report-selection',method:'POST'}),e=>e.code==='ai_provider_disabled');
 await assert.rejects(h({path:'/v1/billing/refresh',method:'POST'}),e=>e.code==='billing_sync_disabled');
 await assert.rejects(h({path:'/v1/profile',method:'GET',headers:{}}),e=>e.code==='profile_runtime_disabled');
 assert.equal(digest({b:2,a:1}),digest({a:1,b:2}));
});
