import test from 'node:test';
import assert from 'node:assert/strict';
import { initializeApp, deleteApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { assertDemoEnvironment, DEMO_PROJECT, FirebaseDemoLedger } from '../core/firebase-demo-ledger.mjs';
import { createFirebaseIdentityVerifier } from '../core/firebase-identity.mjs';
import { createDemoGateway } from '../core/firebase-demo-gateway.mjs';

assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT});
const db=getFirestore(app);
const auth=getAuth(app);
const authBase='http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1';
const firestoreBase='http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+DEMO_PROJECT+'/databases/(default)/documents';
async function user(name) {
  const response=await fetch(authBase+'/accounts:signUp?key=demo-emulator-key',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({email:name+'@example.invalid',password:'SyntheticTestOnly-1234',returnSecureToken:true})});
  assert.equal(response.status,200);
  return response.json();
}
function request(path,token,method='GET',body) {
  return fetch(firestoreBase+'/'+path,{method,headers:{...(token?{authorization:'Bearer '+token}:{}),...(body?{'content-type':'application/json'}:{})},...(body?{body:JSON.stringify(body)}:{})});
}
test('isolated Auth and Firestore emulator: verified UID, durable reservation and access rules', {timeout:90000}, async()=>{
  try {
    const alice=await user('fixture-alice'),bob=await user('fixture-bob');
    const now=Date.now();
    const options={globalMonthlyBudgetMilliKrw:1000000,clock:()=>now};
    const ledger=new FirebaseDemoLedger(db,options);
    await ledger.seedVerifiedUserForTest(alice.localId,{accountActive:true,adult:true,aiConsent:true,consentVersion:'v1',state:'paid_active',verified:true,verifiedAt:now,paidStart:now-1,paidExpiresAt:now+86400000,billingWindow:'fixture'});
    // App Check verification is a synthetic fixture; real App Check must be tested separately.
    const verifyIdentity=createFirebaseIdentityVerifier({auth,appCheck:{verifyToken:async t=>{if(t!=='demo-app-fixture')throw Error('invalid');return {appId:'demo-app'};}},allowedAppIds:['demo-app']});
    const headers={authorization:'Bearer '+alice.idToken,'x-firebase-appcheck':'demo-app-fixture','idempotency-key':'demo_request_1'};
    const requestBody={method:'POST',path:'/v1/ai/coach',headers,body:{intent:'synthetic_preview'}};
    assert.equal(await verifyIdentity(headers),alice.localId);
    await assert.rejects(verifyIdentity({...headers,authorization:'Bearer invalid'}),e=>e.code==='invalid_credentials');
    const result=await createDemoGateway({ledger,verifyIdentity})(requestBody);
    assert.equal(result.status,'settled');assert.equal(result.replay,false);
    const again=await createDemoGateway({ledger:new FirebaseDemoLedger(db,options),verifyIdentity})(requestBody);
    assert.equal(again.replay,true);
    const projection='users/'+alice.localId+'/entitlement/status';
    await db.doc(projection).set({state:'fixture'});
    assert.equal((await request(projection,alice.idToken)).status,200);
    assert.equal((await request(projection,bob.idToken)).status,403);
    assert.equal((await request(projection,null)).status,403);
    assert.equal((await request(projection,alice.idToken,'PATCH',{fields:{state:{stringValue:'forged'}}})).status,403);
    assert.equal((await request('internalLedger/demoPolicy',alice.idToken)).status,403);
    assert.equal((await request('users/'+alice.localId+'/profile/data',alice.idToken,'PATCH',{fields:{adult:{booleanValue:true}}})).status,403);
  } finally { await db.terminate();await deleteApp(app); }
});
