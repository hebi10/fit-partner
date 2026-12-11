import test from 'node:test';
import assert from 'node:assert/strict';
import {deflateSync,crc32} from 'node:zlib';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {RuntimePrivateMedia} from '../runtime/private-media.mjs';
import {RuntimeMediaPublication} from '../runtime/media-publication.mjs';
import {RuntimeMealPhotoLedger,createMealPhotoHandler} from '../runtime/meal-photo-ledger.mjs';
import {RuntimeReportLedger} from '../runtime/report-ledger.mjs';
import {ownerKey,digest} from '../runtime/runtime-contract.mjs';
import {validateMealEstimate} from '../runtime/openai-meal-photo.mjs';

assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'media-runtime-test');
// Isolate shared budget state from other parallel runtime tests.
const db=getFirestore(app,'media-runtime-test');
const now=Date.parse('2026-12-10T00:00:00Z'),clock=()=>now;
const price={version:'test-v1',model:'fixture-model',inputMilliKrwPerMillion:1000000,outputMilliKrwPerMillion:2000000,inputCeiling:2048,outputLimit:128,globalMonthlyBudgetMilliKrw:50000};
const billing={packageName:'com.haebi.fitpartner',productId:'fixture_monthly',basePlanId:'monthly'};
const profile=(uid)=>({ownerKey:ownerKey(uid),revision:1,active:true,adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,consentVersion:'v1'});
const ref=uid=>db.doc('runtimeAccounts/'+ownerKey(uid));
async function seed(uid,paid=false){
 const row=profile(uid);
 if(paid)row.paid={...billing,accountDigest:ownerKey(uid),tokenDigest:'b'.repeat(64),verifiedAt:now,startAt:now-1000,expiresAt:now+86400000,subscriptionState:'SUBSCRIPTION_STATE_ACTIVE',acknowledgementState:'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED',revoked:false,testPurchase:false};
 await ref(uid).set(row);
}
function chunk(name,body){const k=Buffer.from(name),out=Buffer.alloc(body.length+12);out.writeUInt32BE(body.length);k.copy(out,4);body.copy(out,8);out.writeUInt32BE(crc32(Buffer.concat([k,body])),body.length+8);return out;}
function image(){const h=Buffer.alloc(13);h.writeUInt32BE(1);h.writeUInt32BE(1,4);h[8]=8;h[9]=2;return Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',h),chunk('IDAT',deflateSync(Buffer.from([0,10,20,30]))),chunk('IEND',Buffer.alloc(0))]);}
const stored=new Map();let putCalls=0,failDelete=false;
const objects={
 async put(name,bytes,sha){assert.ok(!stored.has(name));putCalls++;stored.set(name,{bytes:Buffer.from(bytes),generation:'1',sha});return '1';},
 async get(name,generation,expected){const r=stored.get(name);assert.equal(r.generation,generation);assert.equal(r.bytes.length,expected);return Buffer.from(r.bytes);},
 async remove(name,generation){if(failDelete)throw Error('synthetic storage failure');const r=stored.get(name);if(r){assert.equal(r.generation,generation);stored.delete(name)}}
};
const upload=(key,purpose='progress')=>({requestKey:key,purpose,date:'2026-12-10',imageBase64:image().toString('base64'),storageConsent:true});
const reject=(promise,code)=>assert.rejects(promise,e=>e.code===code);
test('private media lifecycle, moderated publication, consent epoch and shared meal/report budgets',{timeout:120000},async()=>{
 try{
 const a='media-fixture-a',b='media-fixture-b',m='media-fixture-moderator',c='media-fixture-c';
 for(const uid of [a,b,m,c])await seed(uid,uid===a);
 const media=new RuntimePrivateMedia(db,{objects,clock});
 const community=new RuntimeMediaPublication(db,{objects,clock,verifyModerator:async uid=>uid===m});
 await reject(media.upload(a,upload('fixture-image-001')),'photo_consent_required');
 await media.consent(a,{version:'v1',accepted:true,expectedRevision:1});
 await community.consent(a,{version:'v1',accepted:true,expectedRevision:2});
 await community.consent(b,{version:'v1',accepted:true,expectedRevision:1});
 const req={...upload('fixture-image-001'),memo:'합성 메모'},photo=await media.upload(a,req);assert.equal(photo.state,'ready');assert.equal(putCalls,1);
 assert.equal((await media.upload(a,req)).replay,true);assert.equal(putCalls,1);
 await reject(media.upload(a,{...req,memo:'다른 합성 메모'}),'photo_request_conflict');
 await reject(media.upload(a,{...req,requestKey:'fixture-invalid-memo',memo:'a'.repeat(201)}),'invalid_photo_memo');
 assert.equal(photo.memo,req.memo);
 await reject(media.read(b,photo.id),'photo_consent_required');
 await reject(media.remove(b,photo.id,photo.revision),'photo_not_found');
 assert.equal((await media.list(a))[0].id,photo.id);assert.equal((await media.list(a))[0].memo,req.memo);assert.equal((await media.read(a,photo.id)).memo,req.memo);assert.equal((await media.list(b)).length,0);assert.equal((await media.read(a,photo.id)).imageBase64,image().toString('base64'));
 const submit={requestKey:'fixture-post-001',photoId:photo.id,photoRevision:photo.revision,caption:'synthetic',publicConsent:true};
 const post=await community.submit(a,submit);
 await reject(community.read(b,post.id),'publication_not_found');
 await reject(community.review(b,{postId:post.id,expectedRevision:1,decision:'approve'}),'moderator_required');
 assert.equal((await community.reviewRead(m,post.id)).imageBase64,image().toString('base64'));
 assert.equal((await community.queue(m,{cursor:null,limit:10})).items.length,1);
 await community.review(m,{postId:post.id,expectedRevision:1,decision:'approve'});
 assert.equal((await community.feed(b,{cursor:null,limit:10})).items[0].id,post.id);
 assert.equal((await community.read(b,post.id,{includeImage:true})).imageBase64,image().toString('base64'));
 // A private memo is independent of the image generation and public grant.
 await media.consent(c,{version:'v1',accepted:true,expectedRevision:1});
 const edit={photoId:photo.id,expectedRevision:photo.revision,expectedMemoRevision:1,memo:'수정된 합성 메모'};
 await reject(media.editMemo(c,edit),'photo_not_found');
 await reject(media.editMemo(a,{...edit,memo:'a'.repeat(201)}),'invalid_photo_memo_request');
 await reject(media.editMemo(a,{...edit,memo:'bad\nmemo'}),'invalid_photo_memo_request');
 const updated=await media.editMemo(a,edit);
 assert.equal(updated.memoRevision,2);assert.equal(updated.revision,photo.revision);assert.equal(updated.memo,edit.memo);
 await reject(media.editMemo(a,{...edit,memo:'stale'}),'photo_memo_conflict');
 const replay=await media.upload(a,req);
 assert.equal(replay.replay,true);assert.equal(replay.memo,edit.memo);assert.equal(replay.memoRevision,2);assert.equal(putCalls,1);
 const current={...edit,expectedMemoRevision:2};
 assert.deepEqual(await media.editMemo(a,current),updated);
 const raced=await Promise.allSettled([media.editMemo(a,{...current,memo:'합성 A'}),media.editMemo(a,{...current,memo:'합성 B'})]);
 assert.equal(raced.filter(x=>x.status==='fulfilled').length,1);
 assert.equal(raced.filter(x=>x.status==='rejected'&&x.reason.code==='photo_memo_conflict').length,1);
 const cleared=await media.editMemo(a,{...current,expectedMemoRevision:3,memo:''});
 assert.equal(cleared.memo,'');assert.equal(cleared.memoRevision,4);assert.equal(cleared.revision,photo.revision);
 const readback=await media.read(a,photo.id);assert.equal(readback.memo,'');assert.equal(readback.imageBase64,image().toString('base64'));
 const visible=await community.read(b,post.id,{includeImage:true});
 assert.equal(visible.imageBase64,image().toString('base64'));assert.equal(Object.hasOwn(visible,'memo'),false);assert.equal(Object.hasOwn(visible,'memoRevision'),false);

 await community.report(b,{postId:post.id,reason:'privacy'});await reject(community.read(b,post.id),'publication_not_found');
 await community.review(m,{postId:post.id,expectedRevision:3,decision:'approve'});
 await media.consent(a,{version:'v1',accepted:false,expectedRevision:3});await reject(community.read(b,post.id),'publication_not_found');
 assert.equal(Object.hasOwn((await media.list(a))[0],'memo'),false);
 assert.equal(Object.hasOwn((await media.list(a))[0],'memoRevision'),false);
 await reject(media.editMemo(a,{...edit,expectedMemoRevision:4}),'photo_consent_required');
 await reject(media.read(a,photo.id),'photo_consent_required');
 await media.consent(a,{version:'v1',accepted:true,expectedRevision:4});await reject(community.read(b,post.id),'publication_not_found');
 const post2=await community.submit(a,{...submit,requestKey:'fixture-post-002'});
 await community.review(m,{postId:post2.id,expectedRevision:1,decision:'approve'});
 await community.block(b,{postId:post2.id});await reject(community.read(b,post2.id),'publication_not_found');
 const post3=await community.submit(a,{...submit,requestKey:'fixture-post-003'});
 await community.review(m,{postId:post3.id,expectedRevision:1,decision:'approve'});
 await community.consent(c,{version:'v1',accepted:true,expectedRevision:2});
 assert.equal((await community.read(c,post3.id)).id,post3.id);
 failDelete=true;const pending=await media.remove(a,photo.id,photo.revision);assert.equal(pending.state,'deleting');
 await reject(community.read(c,post3.id),'publication_not_found');
 failDelete=false;assert.equal((await media.remove(a,photo.id,pending.revision)).state,'deleted');
 assert.equal((await media.list(a)).length,0);
 const meal=await media.upload(a,upload('fixture-meal-001','meal'));
 const ledger=new RuntimeMealPhotoLedger(db,{pricing:price,billing,clock}),reports=new RuntimeReportLedger(db,{pricing:price,billing,clock});
 const mealInput={photoId:meal.id,photoRevision:meal.revision,requestKey:'fixture-meal-request-001',aiConsentVersion:'v1',foodOnlyConfirmed:true};
 await reject(ledger.reserve(a,{...mealInput,foodOnlyConfirmed:false}),'meal_photo_consent_required');
 await db.doc('runtimeReports/'+digest([ownerKey(a),'fixture-report-one'])).set({ownerKey:ownerKey(a),reportId:'fixture-report-one',ready:true,revision:1,periodKey:'week:2026-W50',factIds:['sleep']});
 const reservation=await ledger.reserve(a,mealInput);
 await reject(reports.reserve(a,{reportId:'fixture-report-one',requestKey:'fixture-report-request-001'}),'request_in_flight');
 assert.deepEqual(await ledger.imageForSend(a,reservation.id,objects),image());
 const estimate=validateMealEstimate({status:'estimated',kcalMin:200,kcalMax:450,proteinMinG:10,proteinMaxG:25,carbMinG:20,carbMaxG:40,fatMinG:5,fatMaxG:15});
 assert.equal((await ledger.settle(a,reservation.id,{usage:{inputTokens:100,outputTokens:20},estimate})).estimate.kcalMax,450);
 assert.equal((await ledger.reserve(a,mealInput)).replay,true);
 const report=await reports.reserve(a,{reportId:'fixture-report-one',requestKey:'fixture-report-request-001'});
 await reports.settle(a,report.id,{usage:{inputTokens:100,outputTokens:20},factIds:['sleep']});
 const budget=(await db.doc('runtimeAiUsage/'+digest([ownerKey(a),'paid:2026-12'])).get()).data();
 assert.equal(budget.count,1);assert.equal(budget.photoCount,1);assert.equal(budget.spent,280);assert.equal(budget.reserved,0);
 // Provider was provably never invoked when the object read failed before dispatch.
 const unsentPhoto=await media.upload(a,upload('fixture-meal-unsent','meal'));
 const unsentInput={...mealInput,photoId:unsentPhoto.id,photoRevision:unsentPhoto.revision,requestKey:'fixture-meal-unsent-001'};
 let providerCalls=0;
 const handler=createMealPhotoHandler({verifyIdentity:async()=>a,ledger,objects:{get:async()=>{throw Error('synthetic pre-send read failure')}},
  provider:async()=>{providerCalls++;throw Error('must not dispatch')}});
 await assert.rejects(handler({method:'POST',path:'/v1/ai/meal-photo',body:unsentInput}),/synthetic pre-send read failure/);
 assert.equal(providerCalls,0);
 const released=await ledger.reserve(a,unsentInput);assert.equal(released.status,'released');assert.equal(released.replay,true);
 const afterRelease=(await db.doc('runtimeAiUsage/'+digest([ownerKey(a),'paid:2026-12'])).get()).data();
 assert.equal(afterRelease.photoCount,1);assert.equal(afterRelease.spent,280);assert.equal(afterRelease.reserved,0);
 const retry=await ledger.reserve(a,{...unsentInput,requestKey:'fixture-meal-unsent-002'});
 assert.equal(retry.replay,false);
 await ledger.releaseUnsent(a,retry.id);
 const other=await media.upload(a,upload('fixture-meal-002','meal'));
 const hold=await ledger.reserve(a,{...mealInput,photoId:other.id,photoRevision:other.revision,requestKey:'fixture-meal-request-002'});
 await media.consent(a,{version:'v1',accepted:false,expectedRevision:5});
 await reject(ledger.imageForSend(a,hold.id,objects),'photo_consent_required');
 const stale=await ledger.settle(a,hold.id,{usage:{inputTokens:100,outputTokens:20},estimate});
 assert.equal(stale.estimate,null);
 // A media owner can delete with consent withdrawn; no paid/AI gate for deletion.
 assert.equal((await media.remove(a,meal.id,meal.revision)).state,'deleted');
 }finally{await db.terminate();await deleteApp(app)}
});
