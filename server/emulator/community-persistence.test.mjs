import test from 'node:test';
import assert from 'node:assert/strict';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getFirestore} from 'firebase-admin/firestore';
import {DEMO_PROJECT,assertDemoEnvironment} from '../core/firebase-demo-ledger.mjs';
import {createDemoCommunityIdentity,FirebaseDemoCommunity,createDemoCommunityHandler} from '../core/firebase-demo-community.mjs';
import {createDemoCommunityHttp} from '../core/demo-community-http.mjs';
assertDemoEnvironment();
async function fixture(name){
 const response=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-emulator-key',
 {method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({email:name+'@example.invalid',password:'SyntheticTestOnly-1234',returnSecureToken:true})});
 assert.equal(response.status,200);return response.json();
}
test('loopback Auth/Firestore community persists review, reports and block across restart',{timeout:90000},async()=>{
 const app=initializeApp({projectId:DEMO_PROJECT},'community-integration');
 const auth=getAuth(app),db=getFirestore(app);
 let http;
 try{
  const [a,b,m]=await Promise.all([fixture('community-test-a'),fixture('community-test-b'),fixture('community-test-admin')]);
  const verifyIdentity=createDemoCommunityIdentity({auth,moderatorUids:[m.localId]});
  const start=async()=>{
   http=createDemoCommunityHttp({handler:createDemoCommunityHandler({verifyIdentity,community:new FirebaseDemoCommunity(db)}),adminLogin:async()=>{throw Error('not used')}});
   return await http.listen(0);
  };
  let port=await start();
  async function call(user,action,body={},expected=200){
   const r=await fetch('http://127.0.0.1:'+port+'/v1/community/'+action,{method:'POST',headers:{'content-type':'application/json','x-fp-demo':'1',...(user?{authorization:'Bearer '+user.idToken}:{})},body:JSON.stringify(body)});
   assert.equal(r.status,expected);return r.json();
  }
  const terms={adult:true,termsAccepted:true,version:'v1'};
  await call(null,'feed',{after:null,limit:10},401);
  await call(a,'enroll',terms);await call(b,'enroll',terms);await call(m,'enroll',terms);
  await call(a,'admin/queue',{},403);
  const p=await call(a,'submit',{key:'fixture-post-persist-001',text:'테스트 게시물 운동완료',publicConsent:true});
  assert.equal((await call(b,'feed',{after:null,limit:10})).items.length,0);
  await call(m,'admin/review',{postId:p.id,revision:1,decision:'approve'});
  await call(b,'react',{postId:p.id,value:true});
  assert.equal((await call(b,'feed',{after:null,limit:10})).items[0].reactionCount,1);
  await http.close();http=null;port=await start();
  assert.equal((await call(b,'feed',{after:null,limit:10})).items[0].id,p.id);
  await call(b,'report',{postId:p.id,reason:'unsafe_advice'});
  assert.equal((await call(a,'feed',{after:null,limit:10})).items.length,0);
  const queue=await call(m,'admin/queue');
  assert.deepEqual(queue[0].reportReasons,['unsafe_advice']);
  await call(m,'admin/review',{postId:p.id,revision:queue[0].revision,decision:'approve'});
  await call(b,'block',{postId:p.id});
  assert.equal((await call(b,'feed',{after:null,limit:10})).items.length,0);
  const blocked=await call(b,'blocked');assert.equal(blocked.length,1);
  await call(b,'unblock',{key:blocked[0].key});
  assert.equal((await call(b,'feed',{after:null,limit:10})).items.length,1);
  const own=await call(a,'own');await call(a,'withdraw',{postId:p.id,revision:own[0].revision});
  assert.equal((await call(b,'feed',{after:null,limit:10})).items.length,0);
  assert.ok((await call(m,'admin/audit')).length>=4);
  const rules=await fetch('http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+DEMO_PROJECT+'/databases/(default)/documents/internalCommunity/demoState',{headers:{authorization:'Bearer '+a.idToken}});
  assert.equal(rules.status,403);
  const page=await fetch('http://127.0.0.1:'+port+'/admin');assert.equal(page.status,200);assert.match(await page.text(),/커뮤니티 관리자/);
 }finally{if(http)await http.close();await db.terminate();await deleteApp(app);}
});
