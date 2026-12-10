import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {RuntimeRateLimiter} from '../runtime/rate-limit.mjs';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {RuntimeReportLedger,createReportAiHandler} from '../runtime/report-ledger.mjs';
import {RuntimeBillingSync} from '../runtime/billing-sync.mjs';
import {RuntimeAccountProfile} from '../runtime/account-profile.mjs';
import {digest,ownerKey,readAccess} from '../runtime/runtime-contract.mjs';
import {TRIAL_MS} from '../core/policy.mjs';

assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'runtime-candidate');
const db=getFirestore(app);
const start=Date.parse('2026-12-10T00:00:00Z');
const pricing={version:'test-v1',model:'fixture-model',inputMilliKrwPerMillion:1_000_000,outputMilliKrwPerMillion:2_000_000,inputCeiling:2048,outputLimit:128,globalMonthlyBudgetMilliKrw:50_000};
const billing={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly'};
const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,heightCm:'175',weightKg:'70',goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const accountRef=uid=>db.doc('runtimeAccounts/'+ownerKey(uid));
async function seed(uid,reportId='fixture-report-one',now=start){
 const p=new RuntimeAccountProfile(db,{clock:()=>now});
 await p.save(uid,{profile,expectedRevision:0});
 await accountRef(uid).update({trial:{everUsed:true,planId:'fixture-plan',startedAt:now-1000,expiresAt:now-1000+TRIAL_MS}});
 await db.doc('runtimeReports/'+digest([ownerKey(uid),reportId])).set({ownerKey:ownerKey(uid),reportId,ready:true,revision:1,periodKey:'week:2026-W50',factIds:['sleep','safety']});
}
const request=(id='fixture-report-one',key='fixture-request-01')=>({reportId:id,requestKey:key});
const usage={inputTokens:100,outputTokens:20};
async function fixtureAccount(name){
  const res=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-emulator-key',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({email:name+'@example.invalid',password:'SyntheticTestOnly-1234',returnSecureToken:true})});
  assert.equal(res.status,200);return res.json();
}

test('runtime authenticated profile, durable report reservation, revocation and billing synchronization',{timeout:120000},async()=>{
 try{
  const signedIn=await fixtureAccount('runtime-report-user');
  const a=signedIn.localId,b='runtime-fixture-b',c='runtime-fixture-c',d='runtime-fixture-d';
  for(const u of [a,b,c,d])await seed(u);
  let now=start,calls=0;
  const ledger=new RuntimeReportLedger(db,{pricing,billing,clock:()=>now});
  const identity=createFirebaseIdentityVerifier({auth:getAuth(app),appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app']});
  const handle=createReportAiHandler({enabled:true,verifyIdentity:identity,ledger,provider:async()=>{calls++;return {usage,factIds:['sleep']}}});
  const call=(uid,input)=>handle({method:'POST',path:'/v1/ai/report-selection',headers:{authorization:'Bearer '+(uid===a?signedIn.idToken:uid),'x-firebase-appcheck':'fixture-app'},body:input});
  const [first,replay]=await Promise.all([call(a,request()),call(a,request())]);
  assert.equal(calls,1);assert.equal([first,replay].filter(x=>x.replay).length,1);
  assert.deepEqual((await call(a,request())).factIds,['sleep','safety']);
  await assert.rejects(call(a,request('fixture-report-one','fixture-request-02')),e=>e.code==='report_period_exists');
  await assert.rejects(call('runtime-fixture-unknown',request()),e=>e.code==='invalid_credentials');
  const durable=new RuntimeReportLedger(db,{pricing,billing,clock:()=>now});
  assert.equal((await durable.reserve(a,request())).replay,true);
  const pending=await durable.reserve(b,request());
  await durable.unknown(b,pending.id);
  await assert.rejects(durable.reserve(b,request('fixture-report-one','fixture-request-02')),e=>e.code==='request_in_flight');
  const before=(await db.doc('runtimeAiControl/global').get()).data().outstanding;
  assert.ok(before>0);
  const pendingC=await durable.reserve(c,request());
  const profiles=new RuntimeAccountProfile(db,{clock:()=>now});
  await profiles.save(c,{expectedRevision:1,profile:{...profile,healthDataAccepted:false,externalAiAccepted:false,heightCm:null,weightKg:null}});
  const result=await durable.settle(c,pendingC.id,{usage,factIds:['sleep']});
  assert.equal(result.factIds,null);assert.equal((await profiles.get(c)).profile.weightKg,null);
  await assert.rejects(durable.reserve(c,request()),e=>e.code==='consent_or_account_required');
  const pendingD=await durable.reserve(d,request());
  await durable.settle(d,pendingD.id,{usage:{inputTokens:10000,outputTokens:10},factIds:['sleep']});
  assert.equal((await db.doc('runtimeAiControl/global').get()).data().halted,true);

  const rate=new RuntimeRateLimiter(db,{clock:()=>now});
  for(let i=0;i<4;i++)await rate.check(a,'billing');
  await assert.rejects(rate.check(a,'billing'),e=>e.code==='rate_limit');
  now+=60000;await rate.check(a,'billing');
  const purchaser='runtime-purchaser-a',other='runtime-purchaser-b';
  await profiles.save(purchaser,{profile,expectedRevision:0});await profiles.save(other,{profile,expectedRevision:0});
  const token='fixture_purchase_for_runtime_1234';
  const hash=t=>createHash('sha256').update(t,'utf8').digest('hex');
  const makeSnapshot=(u,t,extra={})=>({...billing,accountDigest:ownerKey(u),tokenDigest:hash(t),verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,
    subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',revoked:false,testPurchase:false,...extra});
  let snapshot=makeSnapshot(purchaser,token);
  const sync=new RuntimeBillingSync(db,{enabled:true,billing,clock:()=>now,reader:async()=>({snapshot})});
  assert.equal((await sync.refresh(purchaser,{purchaseToken:token})).state,'paid_active');
  assert.equal(readAccess((await accountRef(purchaser).get()).data(),ownerKey(purchaser),now,billing).tier,'paid');
  assert.equal((await sync.refresh(purchaser,{purchaseToken:token})).replay,true);
  // Simulate a compromised normalized result claiming the same token belongs to a different owner.
  snapshot=makeSnapshot(other,token);
  await assert.rejects(sync.refresh(other,{purchaseToken:token}),e=>e.code==='purchase_binding_conflict');
  assert.equal(await sync.invalidate(hash(token)),true);
  snapshot=makeSnapshot(purchaser,token);
  await assert.rejects(sync.refresh(purchaser,{purchaseToken:token}),e=>e.code==='stale_verification');
  const invalid=(await accountRef(purchaser).get()).data();
  assert.throws(()=>readAccess(invalid,ownerKey(purchaser),now,billing),e=>e.code==='billing_reverification_required');
  now+=1000;
  snapshot=makeSnapshot(purchaser,token,{revoked:true});
  assert.equal((await sync.refresh(purchaser,{purchaseToken:token})).state,'revoked');
  const revoked=(await accountRef(purchaser).get()).data();
  assert.throws(()=>readAccess(revoked,ownerKey(purchaser),now,billing),e=>e.code==='entitlement_required');
 }finally{await db.terminate();await deleteApp(app)}
});
