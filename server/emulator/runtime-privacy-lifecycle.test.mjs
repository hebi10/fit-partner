import test from 'node:test';
import assert from 'node:assert/strict';
import {randomBytes} from 'node:crypto';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {RuntimeRecordSync} from '../runtime/record-sync.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
import {ownerKey} from '../runtime/runtime-contract.mjs';
import {cleanupExpiredRecordDrafts,RuntimeDeletionIntake,removeLockedAccountRecordData} from '../runtime/privacy-lifecycle.mjs';

assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'privacy-lifecycle-test');
const db=getFirestore(app,'privacy-lifecycle');
const a='fixture-privacy-a',b='fixture-privacy-b',key=randomBytes(32);
const account=uid=>db.doc('runtimeAccounts/'+ownerKey(uid)),profile=uid=>db.doc('runtimeProfiles/'+ownerKey(uid));
const backup=uid=>db.doc('runtimeRecordBackups/'+ownerKey(uid)),draft=uid=>db.doc('runtimeRecordSyncDrafts/'+ownerKey(uid));
const job=uid=>db.doc('runtimeDeletionIntakes/'+ownerKey(uid));
const accountRow=uid=>({ownerKey:ownerKey(uid),revision:1,active:true,adultConfirmed:true,termsAccepted:true,
 privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:false,consentVersion:'v1'});
const profileRow={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,
 externalAiAccepted:false,heightCm:null,weightKg:null,goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
const fixture=(date,weight)=>({kind:'checkin',id:date,value:JSON.stringify({schema:1,date,zone:'Asia/Seoul',weight,sleep:480,condition:3,water:1000})});
const expected=m=>({expectedAccountRevision:m.accountRevision,expectedRevision:m.revision,expectedEpoch:m.epoch});
const reject=(p,code)=>assert.rejects(p,e=>e.code===code);
let now=Date.parse('2026-12-15T00:00:00Z');
const clock=()=>now;
const syncOptions={keyVersion:'fixture-privacy-key',readKey:async()=>key,clock};
const sync=new RuntimeRecordSync(db,syncOptions);
const id='fixture-privacy-delete-01';

test('fresh-auth server export, expired encrypted draft cleanup and fenced record-deletion phase preserve other owners',{timeout:90000},async()=>{
 try{
  for(const uid of [a,b]){
   await account(uid).set(accountRow(uid));await profile(uid).set({ownerKey:ownerKey(uid),revision:1,profile:profileRow,updatedAt:now});
  }
  const one=fixture('2026-12-01',71000),two=fixture('2026-12-02',72000),other=fixture('2026-12-03',73000);
  const consentA=await sync.consent(a,{version:'v1',accepted:true,expectedRevision:1});
  const consentB=await sync.consent(b,{version:'v1',accepted:true,expectedRevision:1});
  const first=await sync.write(a,{...expected(consentA),entries:[one]});
  const theirs=await sync.write(b,{...expected(consentB),entries:[other]});
  // Age first draft, then create a newer draft under the other account.
  const startA={...expected(first),requestKey:'fixture-old-draft-01',parts:1,patchCount:1,targetCount:2};
  await sync.beginPatch(a,startA);await sync.stagePatch(a,{draftId:startA.requestKey,index:0,entries:[two]});
  now+=16*60*1000;
  const startB={...expected(theirs),requestKey:'fixture-new-draft-02',parts:1,patchCount:1,targetCount:2};
  await sync.beginPatch(b,startB);await sync.stagePatch(b,{draftId:startB.requestKey,index:0,entries:[two]});
  const cleaned=await cleanupExpiredRecordDrafts(db,{clock,limit:10});
  assert.deepEqual(cleaned,{scanned:1,removed:1,skipped:0,invalid:0});
  assert.equal((await draft(a).get()).exists,false);
  assert.equal((await draft(a).collection('runtimeSyncDraftParts').get()).size,0);
  assert.equal((await draft(b).get()).exists,true);
  assert.deepEqual((await sync.read(a)).entries,[one]);
  assert.deepEqual((await sync.read(b)).entries,[other]);
  assert.equal((await cleanupExpiredRecordDrafts(db,{clock})).removed,0);
  // Corruption is not a license to delete a different owner's part.
  const wrong=ownerKey('fixture-invalid-draft');
  const bad=db.doc('runtimeRecordSyncDrafts/'+wrong);
  await bad.set({owner:wrong,id:'fixture-invalid-draft-01',expiresAt:now-1,next:1});
  const badPart=bad.collection('runtimeSyncDraftParts').doc('part-00');
  await badPart.set({owner:ownerKey(b),draftId:'fixture-invalid-draft-01',index:0});
  assert.deepEqual(await cleanupExpiredRecordDrafts(db,{clock}),{scanned:1,removed:0,skipped:0,invalid:1});
  assert.equal((await badPart.get()).exists,true);
  await badPart.delete();await bad.delete();

  // Build a committed v2 snapshot, then withdraw synchronization consent.
  const migrate={...expected(first),requestKey:'fixture-migrate-privacy',parts:1,patchCount:1,targetCount:2};
  await sync.beginPatch(a,migrate);await sync.stagePatch(a,{draftId:migrate.requestKey,index:0,entries:[two]});
  const committed=await sync.commitPatch(a,{draftId:migrate.requestKey});
  const revoked=await sync.consent(a,{version:'v1',accepted:false,expectedRevision:committed.accountRevision});
  await reject(sync.manifest(a),'record_backup_consent_required');
  let authTime=now/1000;
  const runtime=createRuntime({auth:{verifyIdToken:async token=>({uid:token==='fixture-a'?a:b,auth_time:authTime})},
   appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app'],db,
   features:{profile:true,recordSync:true,recordSyncV2:true,privacyExport:true},recordSync:syncOptions,clock});
  const call=(uid,path,body={})=>runtime({method:'POST',path:'/v1/privacy/export/'+path,
   headers:{authorization:'Bearer '+(uid===a?'fixture-a':'fixture-b'),'x-firebase-appcheck':'fixture-app-check'},body});
  authTime-=301;await reject(call(a,'records/manifest'),'recent_auth_required');authTime=now/1000;
  const p=await call(a,'profile');assert.equal(p.scope,'server-profile');assert.deepEqual(p.profile,profileRow);
  const manifest=await call(a,'records/manifest');assert.equal(manifest.consent,false);assert.equal(manifest.count,2);
  const page=await call(a,'records/page',{...expected(manifest),index:0});
  assert.deepEqual(page.entries,[one,two]);
  const bm=await call(b,'records/manifest');assert.deepEqual((await call(b,'records/page',{...expected(bm),index:0})).entries,[other]);
  await reject(call(b,'records/manifest',{uid:a}),'invalid_export_request');
  await reject(call(a,'records/page',{...expected(committed),index:0}),'record_backup_changed');

  // Intake cannot remove anything, and replay is idempotent. No external runtime route.
  const intake=new RuntimeDeletionIntake(db,{clock});
  const input={requestId:id,expectedAccountRevision:revoked.accountRevision,confirmation:'delete-account',subscriptionAcknowledged:true};
  await reject(intake.prepare(a,{...input,subscriptionAcknowledged:false}),'invalid_deletion_request');
  await reject(intake.prepare(a,{...input,uid:b}),'invalid_deletion_request');
  const firstRequest={...input,requestId:'fixture-cancelled-request'};
  await intake.prepare(a,firstRequest);
  const cancelInput={requestId:firstRequest.requestId};
  await reject(intake.cancel(b,cancelInput),'deletion_not_cancellable');
  const cancelled=await intake.cancel(a,cancelInput);
  assert.deepEqual(cancelled,{...cancelInput,state:'cancelled',deleted:false});
  assert.deepEqual(await new RuntimeDeletionIntake(db,{clock}).cancel(a,cancelInput),cancelled);
  await reject(intake.prepare(a,firstRequest),'deletion_request_cancelled');
  assert.equal((await profile(a).get()).exists,true);
  assert.equal((await backup(a).get()).exists,true);
  const prepared=await intake.prepare(a,input);
  assert.deepEqual(prepared,{state:'prepared',requestId:id,preparedAt:now,deleted:false});
  assert.deepEqual(await intake.prepare(a,input),prepared);
  assert.deepEqual(await intake.get(b),{state:'none',deleted:false});
  await reject(intake.prepare(a,{...input,requestId:'fixture-other-request'}),'deletion_request_conflict');
  await reject(removeLockedAccountRecordData(db,{uid:a,requestId:id,clock}),'deletion_not_fenced');
  assert.equal((await account(a).get()).data().active,true);
  assert.equal((await profile(a).get()).exists,true);

  // Only synthetic test fixture simulates future trusted orchestrator's durable fence.
  await account(a).update({active:false,deletionRequestId:id});
  await job(a).update({state:'processing'});
  await reject(intake.cancel(a,{requestId:id}),'deletion_not_cancellable');
  const forged=backup(a).collection('runtimeSyncBackupParts').doc('part-31');
  await forged.set({owner:ownerKey(b),index:31});
  await reject(removeLockedAccountRecordData(db,{uid:a,requestId:id,clock}),'deletion_integrity_error');
  assert.equal((await profile(a).get()).exists,true);
  await forged.delete();
  assert.deepEqual(await removeLockedAccountRecordData(db,{uid:a,requestId:id,clock}),{state:'records_removed',deleted:false});
  assert.deepEqual(await removeLockedAccountRecordData(db,{uid:a,requestId:id,clock}),{state:'records_removed',deleted:false});
  assert.equal((await profile(a).get()).exists,false);
  assert.equal((await backup(a).get()).exists,false);
  assert.equal((await backup(a).collection('runtimeSyncBackupParts').get()).size,0);
  assert.equal((await account(a).get()).exists,true);
  assert.equal((await profile(b).get()).exists,true);
  assert.equal((await intake.get(a)).state,'records_removed');
  assert.equal((await draft(b).get()).exists,true);
  assert.deepEqual((await sync.read(b)).entries,[other]);
  await reject(call(a,'records/manifest'),'account_required');
 }finally{key.fill(0);await db.terminate();await deleteApp(app)}
});
