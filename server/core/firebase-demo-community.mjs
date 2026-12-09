import {createHash} from 'node:crypto';
import {FixtureCommunityStore} from './community-fixture.mjs';
import {PolicyError} from './policy.mjs';
import {assertDemoEnvironment} from './firebase-demo-ledger.mjs';
const fail=(status,code)=>{throw new PolicyError(status,code)};
const hash=s=>createHash('sha256').update(s).digest('hex');
function exact(body,keys){
 if(!body||typeof body!=='object'||Array.isArray(body)||Object.keys(body).sort().join(',')!==[...keys].sort().join(','))fail(400,'invalid_request_fields');
}
export function createDemoCommunityIdentity({auth,moderatorUids=[],env=process.env}){
 assertDemoEnvironment(env);
 if(typeof auth?.verifyIdToken!=='function'||!Array.isArray(moderatorUids)||moderatorUids.some(v=>typeof v!=='string'||!v||v.length>128))throw Error('Demo identity configuration required');
 const moderators=new Set(moderatorUids);
 return async headers=>{
  const token=typeof headers?.authorization==='string'?/^Bearer ([^\s]{1,8192})$/.exec(headers.authorization):null;
  if(!token)fail(401,'credentials_required');
  let decoded;
  try{decoded=await auth.verifyIdToken(token[1],true)}catch{fail(401,'invalid_credentials')}
  if(typeof decoded?.uid!=='string'||!decoded.uid||decoded.uid.length>128||typeof decoded.email!=='string'||!decoded.email.endsWith('@example.invalid'))fail(403,'fixture_identity_required');
  return {uid:'fixture-community-'+hash(decoded.uid),moderator:moderators.has(decoded.uid)};
 };
}

/** Bounded emulator transaction adapter; no production roles, collection rules or HTTP exposure. */
export class FirebaseDemoCommunity{
 #db;#options;#ref;
 constructor(db,{env=process.env,clock=()=>Date.now()}={}){
  assertDemoEnvironment(env);
  if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function')throw Error('Firestore required');
  this.#db=db;this.#options={env,clock};this.#ref=db.doc('internalCommunity/demoState');
 }
 async perform(actor,action,body){
  if(!actor||!/^fixture-community-[a-f0-9]{64}$/.test(actor.uid??'')||typeof actor.moderator!=='boolean')fail(401,'fixture_identity_required');
  if(action.startsWith('admin/')&&!actor.moderator)fail(403,'moderator_required');
  const uid=actor.uid;
  return this.#db.runTransaction(async tx=>{
   const doc=await tx.get(this.#ref);
   const s=FixtureCommunityStore.restoreSnapshot(doc.exists?JSON.parse(doc.data().snapshot):null,this.#options);
   s.syncTrustedRole(uid,actor.moderator);
   let result;
   switch(action){
    case 'enroll':exact(body,['adult','termsAccepted','version']);if(body.version!=='v1')fail(403,'community_terms_required');
      result=s.enroll(uid,{adult:body.adult,termsAccepted:body.termsAccepted,moderator:actor.moderator});break;
    case 'feed':exact(body,['after','limit']);result=s.feed(uid,body);break;
    case 'own':exact(body,[]);result=s.ownPosts(uid);break;
    case 'submit':exact(body,['key','text','publicConsent']);result=s.submit(uid,body.key,{text:body.text,publicConsent:body.publicConsent});break;
    case 'react':exact(body,['postId','value']);result=s.react(uid,body.postId,body.value);break;
    case 'report':exact(body,['postId','reason']);result=s.report(uid,body.postId,body.reason);break;
    case 'block':exact(body,['postId']);result=s.blockPostAuthor(uid,body.postId);break;
    case 'blocked':exact(body,[]);result=s.blockedAliases(uid);break;
    case 'unblock':exact(body,['key']);result=s.unblockAlias(uid,body.key);break;
    case 'withdraw':exact(body,['postId','revision']);result=s.withdraw(uid,body.postId,body.revision);break;
    case 'attendance':exact(body,['start']);result=s.weeklyAttendance(uid,body.start);break;
    case 'admin/queue':exact(body,[]);result=s.queue(uid);break;
    case 'admin/review':exact(body,['postId','revision','decision']);result=s.review(uid,body.postId,body.revision,body.decision);break;
    case 'admin/audit':exact(body,[]);result=s.audit(uid);break;
    default:fail(404,'unknown_community_route');
   }
   const snapshot=JSON.stringify(s.exportSnapshot());
   if(Buffer.byteLength(snapshot,'utf8')>512*1024)fail(503,'fixture_community_capacity');
   tx.set(this.#ref,{schema:1,snapshot});
   return result;
  });
 }
}
export function createDemoCommunityHandler({verifyIdentity,community}){
 if(typeof verifyIdentity!=='function'||typeof community?.perform!=='function')throw Error('Community adapter required');
 return async ({method,path,headers,body})=>{
   if(method!=='POST'||typeof path!=='string'||!path.startsWith('/v1/community/'))fail(404,'unknown_community_route');
   if(headers?.['x-fp-demo']!=='1')fail(403,'demo_header_required');
   const actor=await verifyIdentity(headers);
   return community.perform(actor,path.slice('/v1/community/'.length),body);
 };
}
