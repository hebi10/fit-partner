import test from 'node:test';
import assert from 'node:assert/strict';
import { createFirebaseIdentityVerifier } from '../core/firebase-identity.mjs';
import { FirebaseDemoLedger, assertDemoEnvironment, DEMO_PROJECT } from '../core/firebase-demo-ledger.mjs';
import { createDemoGateway } from '../core/firebase-demo-gateway.mjs';
const env={GCLOUD_PROJECT:DEMO_PROJECT,FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080',FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'};
const now=Date.parse('2026-12-09T00:00:00Z');
const paid={accountActive:true,adult:true,aiConsent:true,consentVersion:'v1',state:'paid_active',verified:true,verifiedAt:now,paidStart:now-1,paidExpiresAt:now+86400000,billingWindow:'fixture'};
const headers={authorization:'Bearer fixture-id','x-firebase-appcheck':'fixture-app','idempotency-key':'fixture_request_1'};
function verifier(override={}) {
  const auth={verifyIdToken:async(token,revoked)=>{assert.equal(token,'fixture-id');assert.equal(revoked,true);return {uid:'fixture-user'};}};
  const appCheck={verifyToken:async token=>{assert.equal(token,'fixture-app');return {appId:'demo-app'};}};
  return createFirebaseIdentityVerifier({auth,appCheck,allowedAppIds:['demo-app'],...override});
}
function fakeDb() {
  let data=null;let chain=Promise.resolve();
  return {doc:path=>({path}),runTransaction(fn){
    const p=chain.then(async()=>{let next=data;const result=await fn({get:async()=>({exists:data!==null,data:()=>data}),set:(_,v)=>{next=structuredClone(v);}});data=next;return result;});
    chain=p.catch(()=>{});return p;
  }};
}
test('identity uses revoked-token check and app allowlist',async()=>{
  assert.equal(await verifier()(headers),'fixture-user');
  await assert.rejects(verifier()({...headers,authorization:undefined}),e=>e.code==='credentials_required');
  await assert.rejects(verifier({auth:{verifyIdToken:async()=>{throw new Error('revoked');}}})(headers),e=>e.code==='invalid_credentials');
  await assert.rejects(verifier({appCheck:{verifyToken:async()=>({appId:'other'})}})(headers),e=>e.code==='identity_not_allowed');
});
test('demo requires isolated project and both emulator hosts',()=>{
  assert.doesNotThrow(()=>assertDemoEnvironment(env));
  assert.doesNotThrow(()=>assertDemoEnvironment({...env,FIREBASE_CONFIG:JSON.stringify({projectId:DEMO_PROJECT})}));
  for(const e of [{GCLOUD_PROJECT:'production'},{FIRESTORE_EMULATOR_HOST:'firestore.googleapis.com:443'},{FIREBASE_AUTH_EMULATOR_HOST:undefined},{GOOGLE_APPLICATION_CREDENTIALS:'/tmp/forbidden'},{FIREBASE_CONFIG:'/tmp/forbidden'},{FIREBASE_CONFIG:JSON.stringify({projectId:'production'})}])assert.throws(()=>assertDemoEnvironment({...env,...e}));
});
test('transaction snapshots survive adapter recreation, duplicate request cannot be recharged',async()=>{
  const db=fakeDb(),options={env,clock:()=>now,globalMonthlyBudgetMilliKrw:1000000};
  const first=new FirebaseDemoLedger(db,options);await first.seedVerifiedUserForTest('fixture-user',paid);
  const g=createDemoGateway({ledger:first,verifyIdentity:verifier(),env});
  const request={method:'POST',path:'/v1/ai/coach',headers,body:{intent:'synthetic_preview'}};
  const result=await Promise.allSettled([g(request),g(request)]);
  assert.ok(result.every(r=>r.status==='fulfilled'));
  assert.equal(result.filter(r=>!r.value.replay).length,1);
  const second=new FirebaseDemoLedger(db,options);
  assert.equal((await createDemoGateway({ledger:second,verifyIdentity:verifier(),env})(request)).replay,true);
});
test('invalid route or input cannot request trial or impersonate a user',async()=>{
  const ledger=new FirebaseDemoLedger(fakeDb(),{env,clock:()=>now,globalMonthlyBudgetMilliKrw:1000000});
  const g=createDemoGateway({ledger,verifyIdentity:verifier(),env});
  await assert.rejects(g({method:'POST',path:'/v1/trial/start',headers,body:{}}),e=>e.code==='unsupported_demo_route');
  await assert.rejects(g({method:'POST',path:'/v1/ai/coach',headers,body:{intent:'synthetic_preview',uid:'other'}}),e=>e.code==='synthetic_request_only');
  await assert.rejects(ledger.settle('fixture-user','id',{kind:'completed',planValidated:true}),/Trial plan/);
});
