import test from 'node:test';
import assert from 'node:assert/strict';
import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
import {cleanupExpiredRecordDrafts,RuntimeDeletionIntake} from '../runtime/privacy-lifecycle.mjs';
import {accountStatus} from '../runtime/account-status.mjs';
import {ownerKey} from '../runtime/runtime-contract.mjs';
const now=Date.UTC(2026,11,15,0,0,0);
const headers={authorization:'Bearer fixture', 'x-firebase-appcheck':'fixture-app-check'};

test('privacy requests require recent sign-in, not freshly refreshed token; normal verifier stays compatible',async()=>{
 let claims={uid:'fixture-owner',auth_time:now/1000-301,iat:now/1000},appId='fixture-app';
 let revoked=false;
 const identity={auth:{verifyIdToken:async(token,checkRevoked)=>{assert.equal(checkRevoked,true);if(revoked)throw Error('revoked');return claims}},
  appCheck:{verifyToken:async()=>({appId})},allowedAppIds:['fixture-app']};
 const normal=createFirebaseIdentityVerifier(identity),recent=createFirebaseIdentityVerifier({...identity,recentAuthMs:300000,clock:()=>now});
 assert.equal(await normal(headers),'fixture-owner');
 await assert.rejects(recent(headers),e=>e.code==='recent_auth_required');
 claims={...claims,auth_time:now/1000-300};assert.equal(await recent(headers),'fixture-owner');
 claims={...claims,auth_time:now/1000+1};await assert.rejects(recent(headers),e=>e.code==='recent_auth_required');
 claims={uid:'fixture-owner',iat:now/1000};await assert.rejects(recent(headers),e=>e.code==='recent_auth_required');
 claims={...claims,auth_time:now/1000};appId='other-app';await assert.rejects(recent(headers),e=>e.code==='identity_not_allowed');
 appId='fixture-app';revoked=true;await assert.rejects(recent(headers),e=>e.code==='invalid_credentials');
 assert.throws(()=>createFirebaseIdentityVerifier({...identity,recentAuthMs:900000}));
});

test('privacy routes remain disabled by default and deletion worker is never exposed',async()=>{
 const identity={auth:{verifyIdToken:async()=>({uid:'fixture-owner',auth_time:now/1000})},
  appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app']};
 const db={doc(){throw Error('unexpected database access')},runTransaction(){throw Error('unexpected write')}};
 const runtime=createRuntime({...identity,db,features:{profile:true},clock:()=>now});
 await assert.rejects(runtime({path:'/v1/privacy/export/profile',method:'POST',headers,body:{}}),e=>e.code==='privacy_export_disabled');
 await assert.rejects(runtime({path:'/v1/privacy/delete',method:'POST',headers,body:{}}),e=>e.code==='unknown_route');
 await assert.rejects(runtime({path:'/v1/privacy/delete/cancel',method:'POST',headers,body:{}}),e=>e.code==='unknown_route');
 assert.throws(()=>createRuntime({...identity,db,features:{profile:true,privacyExport:true}}),e=>e.code==='privacy_export_dependencies_required');
 assert.equal(accountStatus(null,ownerKey('fixture-owner'),{now,features:{profile:true}}).features.privacyExport,false);
 await assert.rejects(cleanupExpiredRecordDrafts(db,{limit:51,clock:()=>now}),e=>e.code==='invalid_cleanup_bounds');
});

test('only the same owner can cancel a pending intake, retries never report account deletion',async()=>{
 const uid='fixture-owner',other='fixture-second',owner=ownerKey(uid);
 const account='runtimeAccounts/'+owner,job='runtimeDeletionIntakes/'+owner;
 const rows=new Map([uid,other].map(id=>['runtimeAccounts/'+ownerKey(id),{ownerKey:ownerKey(id),active:true,revision:1}]));
 const db={
  doc:path=>({path,get:async()=>({exists:rows.has(path),data:()=>rows.get(path)})}),
  runTransaction:async work=>work({get:ref=>ref.get(),set:(ref,value)=>rows.set(ref.path,value)})
 };
 const input={requestId:'fixture-request-01',confirmation:'delete-account',expectedAccountRevision:1,subscriptionAcknowledged:true};
 const cancel={requestId:input.requestId};
 const intake=new RuntimeDeletionIntake(db,{clock:()=>now});
 const prepared=await intake.prepare(uid,input);
 assert.deepEqual(await intake.get(uid),prepared);
 await assert.rejects(intake.cancel(other,cancel),e=>e.code==='deletion_not_cancellable');
 await assert.rejects(intake.cancel(uid,{...cancel,uid:other}),e=>e.code==='invalid_deletion_request');
 rows.set(account,{...rows.get(account),revision:2});
 await assert.rejects(intake.prepare(uid,input),e=>e.code==='account_revision_conflict');
 const cancelled={...cancel,state:'cancelled',deleted:false};
 assert.deepEqual(await intake.cancel(uid,cancel),cancelled);
 const resumed=new RuntimeDeletionIntake(db,{clock:()=>now+1});
 assert.deepEqual(await resumed.cancel(uid,cancel),cancelled);
 assert.deepEqual(await resumed.get(uid),{...cancelled,preparedAt:now});
 await assert.rejects(resumed.prepare(uid,{...input,expectedAccountRevision:2}),e=>e.code==='deletion_request_cancelled');
 const next={...input,expectedAccountRevision:2,requestId:'fixture-request-02'};
 assert.equal((await resumed.prepare(uid,next)).state,'prepared');
 await assert.rejects(resumed.cancel(uid,cancel),e=>e.code==='deletion_not_cancellable');
 rows.set(job,{...rows.get(job),state:'processing'});
 await assert.rejects(resumed.cancel(uid,{requestId:next.requestId}),e=>e.code==='deletion_not_cancellable');
 assert.equal((await resumed.get(uid)).deleted,false);
 rows.set(job,{...rows.get(job),state:'records_removed'});
 await assert.rejects(resumed.get(uid),e=>e.code==='deletion_integrity_error');
 rows.set(job,{...rows.get(job),recordDataRemovedAt:now+2});
 assert.equal((await resumed.get(uid)).deleted,false);
 assert.equal(rows.get(account).active,true);
});
