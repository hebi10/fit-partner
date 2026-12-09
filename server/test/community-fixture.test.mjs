import test from 'node:test';
import assert from 'node:assert/strict';
import {FixtureCommunityStore} from '../core/community-fixture.mjs';
const env={GCLOUD_PROJECT:'demo-fit-partner-fp05',FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080',FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'};
const a='fixture-community-a',b='fixture-community-b',c='fixture-community-c',m='fixture-moderator';
const create=()=>{
 const store=new FixtureCommunityStore({env,clock:()=>1000});
 for(const uid of [a,b,c])store.seedUserForTest(uid,{adult:true,termsAccepted:true});
 store.seedUserForTest(m,{adult:true,termsAccepted:true,moderator:true});
 return store;
};
const code=(fn,value)=>assert.throws(fn,e=>e.code===value);
const post=(s,uid=a,key='fixture-post-001',text='테스트 게시물 운동완료')=>s.submit(uid,key,{text,publicConsent:true});
const publish=(s,uid=a,key='fixture-post-001')=>{const p=post(s,uid,key);s.review(m,p.id,1,'approve');return p.id;};
test('minor, declined terms, unknown user and no publication consent denied',()=>{
 const s=create();s.seedUserForTest('fixture-minor',{adult:false,termsAccepted:true});s.seedUserForTest('fixture-declined',{adult:true,termsAccepted:false});
 for(const uid of ['fixture-minor','fixture-declined','fixture-unknown'])code(()=>post(s,uid),'community_access_denied');
 code(()=>s.submit(a,'fixture-post-001',{text:'테스트 게시물 기록',publicConsent:false}),'explicit_public_consent_required');
 code(()=>s.submit(a,'fixture-post-001',{text:'테스트 게시물 기록',publicConsent:true,photoUrl:'https://example.invalid/private'}),'invalid_post');
 code(()=>post(s,a,'fixture-post-001','real contact 01012345678'),'synthetic_text_required');
});
test('pending review invisible and only trusted different moderator may publish',()=>{
 const s=create();const p=post(s);assert.equal(s.feed(b).items.length,0);
 code(()=>s.review(a,p.id,1,'approve'),'moderator_required');
 s.seedUserForTest(a,{adult:true,termsAccepted:true,moderator:true});
 code(()=>s.review(a,p.id,1,'approve'),'self_review_forbidden');
 assert.equal(s.queue(m).length,1);
 s.review(m,p.id,1,'approve');
 const item=s.feed(b).items[0];assert.equal(item.id,p.id);assert.equal('author' in item,false);assert.equal('health' in item,false);
 assert.equal(s.audit(m).at(-1).action,'review_approve');
});
test('idempotency conflict and stale moderation revisions fail closed',()=>{
 const s=create();const p=post(s);
 assert.equal(post(s).replay,true);code(()=>post(s,a,'fixture-post-001','테스트 게시물 다른내용'),'idempotency_conflict');
 s.review(m,p.id,1,'approve');code(()=>s.review(m,p.id,1,'hide'),'review_conflict');
});
test('report immediately suspends visibility and re-review is audited',()=>{
 const s=create();const id=publish(s);
 const r=s.report(b,id,'unsafe_advice');assert.equal(s.feed(c).items.length,0);
 assert.equal(s.report(b,id,'unsafe_advice').receipt,r.receipt);assert.equal(s.report(b,id,'unsafe_advice').replay,true);
 assert.deepEqual(s.queue(m)[0].reportReasons,['unsafe_advice']);
 code(()=>s.queue(a),'moderator_required');
 s.review(m,id,3,'approve');assert.equal(s.feed(c).items.length,1);
 assert.ok(s.audit(m).some(x=>x.action==='report_received'));
});
test('block is bidirectional and also prevents reactions and report access',()=>{
 const s=create();const aId=publish(s,a),bId=publish(s,b,'fixture-post-002');
 s.block(a,b,true);assert.equal(s.feed(a).items.some(p=>p.id===bId),false);
 assert.equal(s.feed(b).items.some(p=>p.id===aId),false);
 code(()=>s.react(b,aId,true),'post_not_found');code(()=>s.report(b,aId,'spam'),'post_not_found');
 assert.equal(s.feed(c).items.length,2);
 s.block(a,b,false);assert.equal(s.feed(b).items.length,2);
});
test('reactions are idempotent, hidden posts and removed owners cannot reappear',()=>{
 const s=create();const id=publish(s);assert.equal(s.react(b,id,true).reactionCount,1);
 assert.equal(s.react(b,id,true).reactionCount,1);assert.equal(s.react(b,id,false).reactionCount,0);
 code(()=>s.withdraw(b,id,2),'post_not_found');
 s.withdraw(a,id,2);assert.equal(s.feed(b).items.length,0);assert.equal(s.ownPosts(a).length,0);
 assert.equal(post(s).state,'deleted');code(()=>s.react(b,id,true),'post_not_found');
 const second=publish(s,a,'fixture-post-002');s.deactivateForTest(a);
 assert.equal(s.feed(b).items.some(x=>x.id===second),false);code(()=>s.feed(a),'community_access_denied');
});
test('cursor stable and validated',()=>{
 const s=create();publish(s,a,'fixture-post-001');publish(s,b,'fixture-post-002');publish(s,c,'fixture-post-003');
 const page=s.feed(m,{limit:2});assert.equal(page.items.length,2);assert.ok(page.next);
 const next=s.feed(m,{limit:2,after:page.next});assert.equal(next.items.length,1);assert.equal(next.next,null);
 assert.equal(new Set([...page.items,...next.items].map(x=>x.id)).size,3);
 code(()=>s.feed(m,{limit:0}),'invalid_page');
});
test('attendance uses distinct verified completed days and weekly range only',()=>{
 const s=create();s.recordAttendanceForTest(a,'2026-12-07',true);s.recordAttendanceForTest(a,'2026-12-07',true);
 s.recordAttendanceForTest(a,'2026-12-09',true);s.recordAttendanceForTest(a,'2026-12-14',true);
 code(()=>s.recordAttendanceForTest(a,'2026-12-08',false),'verified_completion_required');
 code(()=>s.recordAttendanceForTest(a,'2026-02-30',true),'verified_completion_required');
 assert.equal(s.weeklyAttendance(a,'2026-12-07').count,2);
 assert.equal(s.weeklyAttendance(b,'2026-12-07').count,0);code(()=>s.weeklyAttendance(a,'2026-12-09'),'monday_required');
});
