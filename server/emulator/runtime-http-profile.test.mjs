import test from 'node:test';
import assert from 'node:assert/strict';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
import {createRuntimeHttpServer} from '../runtime/http-boundary.mjs';
import {reviewedProfileHostConfig} from '../runtime/profile-host.mjs';
assertDemoEnvironment();
test('actual HTTP to Auth and Firestore emulator saves profiles, checks ownership and exposes no grant',{timeout:90000},async()=>{
 const app=initializeApp({projectId:DEMO_PROJECT},'runtime-http-profile-test'),db=getFirestore(app),auth=getAuth(app);
 const identity={auth,appCheck:{verifyToken:async token=>{assert.equal(token,'fixture-app-check');return {appId:'fixture-app'}}},allowedAppIds:['fixture-app']};
 const server=createRuntimeHttpServer({runtime:createRuntime({...identity,db,features:{profile:true,recordSync:true,privacyExport:true},recordSync:{keyVersion:'fixture-http-export',readKey:async()=>Buffer.alloc(32,1)}}),verifyIdentity:createFirebaseIdentityVerifier(identity)});
 async function signup(name){
  const r=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-emulator-key',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({email:name+'@example.invalid',password:'SyntheticTestOnly-1234',returnSecureToken:true})});assert.equal(r.status,200);return (await r.json()).idToken;
 }
 try{
  assert.throws(()=>reviewedProfileHostConfig({...process.env,FP_PROFILE_RUNTIME_ENABLED:'true',FP_REVIEWED_POLICIES_VERSION:'v1',FP_MANAGED_HTTPS_INGRESS:'true'}),/emulators/);
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const base='http://127.0.0.1:'+server.address().port;
  const a=await signup('runtime-http-a'),b=await signup('runtime-http-b');
  const call=async(token,path,body,expected=200)=>{
   const r=await fetch(base+path,{method:body===undefined?'GET':'POST',headers:{authorization:'Bearer '+token,'x-firebase-appcheck':'fixture-app-check',...(body===undefined?{}:{'content-type':'application/json'})},...(body===undefined?{}:{body:JSON.stringify(body)})});
   assert.equal(r.status,expected);return r.json();
  };
  assert.deepEqual(await call(a,'/v1/profile'),{revision:0,profile:null});
  const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:false,externalAiAccepted:false,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
  await call(a,'/v1/profile',{expectedRevision:0,profile});
  assert.deepEqual(await call(a,'/v1/profile'),{revision:1,profile});
  assert.deepEqual(await call(b,'/v1/profile'),{revision:0,profile:null});
  await call(a,'/v1/profile',{expectedRevision:0,profile},409);
  const status=await call(a,'/v1/account/status');assert.equal(status.registered,true);assert.equal(status.accountRevision,1);assert.equal(status.serviceState,'consent_required');assert.equal(status.features.billingRefresh,false);
  await call(a,'/v1/ai/report-selection',{},503);
  // Actual Auth emulator auth_time and HTTP route, bounded owner-only read.
  const exported=await call(a,'/v1/privacy/export/profile',{});assert.equal(exported.scope,'server-profile');assert.deepEqual(exported.profile,profile);
  assert.deepEqual(await call(b,'/v1/privacy/export/profile',{}),{schema:1,scope:'server-profile',revision:0,profile:null});
  const response=await fetch(base+'/v1/privacy/export/profile',{method:'POST',headers:{authorization:'Bearer '+a,'x-firebase-appcheck':'fixture-app-check','content-type':'application/json'},body:'{}'});
  assert.equal(response.status,200);assert.equal(response.headers.get('cache-control'),'private, no-store');
  await call(a,'/v1/privacy/export/profile',{owner:'fixture-other'},400);
 }finally{await new Promise(resolve=>server.close(resolve));await db.terminate();await deleteApp(app);}
});
