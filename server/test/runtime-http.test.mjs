import test from 'node:test';
import assert from 'node:assert/strict';
import {createRuntimeHttpServer} from '../runtime/http-boundary.mjs';
import {accountStatus} from '../runtime/account-status.mjs';
import {ownerKey} from '../runtime/runtime-contract.mjs';
import {PolicyError,TRIAL_MS} from '../core/policy.mjs';

const headers={authorization:'Bearer fixture-id-token','x-firebase-appcheck':'fixture-appcheck','content-type':'application/json'};
async function withServer(run){
 let calls=0,verified=0;
 const s=createRuntimeHttpServer({verifyIdentity:async h=>{verified++;if(h.authorization!==headers.authorization)throw new PolicyError(401,'invalid_credentials');return 'fixture-user';},
  runtime:async r=>{calls++;if(r.body?.fail)throw Error('private token and provider response');return {ok:true}}});
 await new Promise(resolve=>s.listen(0,'127.0.0.1',resolve));
 try{await run('http://127.0.0.1:'+s.address().port,()=>({calls,verified}))}finally{await new Promise(resolve=>s.close(resolve))}
}
test('HTTP gateway rejects unauthenticated and cross-origin requests before runtime',()=>withServer(async(base,state)=>{
 assert.equal((await fetch(base+'/healthz')).status,200);
 assert.equal((await fetch(base+'/v1/profile')).status,401);
 assert.equal((await fetch(base+'/v1/profile',{headers:{...headers,origin:'https://example.invalid'}})).status,403);
 assert.equal((await fetch(base+'/v1/profile?owner=other',{headers})).status,404);
 assert.equal((await fetch(base+'/v1/profile',{headers:{...headers,authorization:'Bearer invalid'}})).status,401);
 assert.deepEqual(state(),{calls:0,verified:1});
}));
test('HTTP gateway bounds JSON, prevents caching and hides upstream errors',()=>withServer(async(base,state)=>{
 let r=await fetch(base+'/v1/profile',{method:'POST',headers,body:'[]'});assert.equal(r.status,400);
 r=await fetch(base+'/v1/profile',{method:'POST',headers,body:JSON.stringify({large:'x'.repeat(70000)})});assert.equal(r.status,413);
 r=await fetch(base+'/v1/profile',{method:'POST',headers,body:JSON.stringify({fail:true})});assert.equal(r.status,500);
 assert.deepEqual(await r.json(),{error:'runtime_unavailable'});
 r=await fetch(base+'/v1/profile',{headers});assert.equal(r.status,200);assert.equal(r.headers.get('cache-control'),'private, no-store');assert.deepEqual(await r.json(),{ok:true});
 assert.equal(state().calls,2);
}));
test('account projection contains no token, owner or role and never restores trial after invalid paid state',()=>{
 const owner=ownerKey('fixture-user'),now=1000;
 const account={ownerKey:owner,revision:1,active:true,adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,consentVersion:'v1',trial:{everUsed:true,planId:'fixture-plan',startedAt:0,expiresAt:TRIAL_MS}};
 const opts={now,features:{profile:true}};
 assert.equal(accountStatus(account,owner,opts).serviceState,'trial_active');
 assert.equal(accountStatus({...account,everPurchased:true},owner,opts).serviceState,'verification_required');
 assert.equal(accountStatus({...account,externalAiAccepted:false},owner,opts).serviceState,'consent_required');
 const result=accountStatus({...account,paid:{tokenDigest:'fixture-only'},billingInvalidated:true,moderator:true},owner,opts);
 assert.equal(result.serviceState,'verification_required');assert.equal(result.features.mealPhoto,false);
 assert.equal('ownerKey' in result,false);assert.equal('moderator' in result,false);assert.equal('paid' in result,false);
 assert.equal(accountStatus(null,owner,opts).registered,false);
});

test('plan feature requires explicitly enabled profile and plan runtime',()=>{
 const owner=ownerKey('fixture-user');const now=1000;
 assert.equal(accountStatus(null,owner,{now,features:{profile:true}}).features.planGeneration,false);
 assert.equal(accountStatus(null,owner,{now,features:{planGeneration:true}}).features.planGeneration,false);
 assert.equal(accountStatus(null,owner,{now,features:{profile:true,planGeneration:true}}).features.planGeneration,true);
});
