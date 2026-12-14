import {digest,ownerKey,requestKey,validInt,exact,fail} from './runtime-contract.mjs';
import {accountRef,photoRef,photoId,assertPhotoAccount,assertReadyPhoto} from './private-media.mjs';
import {imageHash} from './private-image.mjs';
import {attendanceRef,assertShareableAttendance,attendanceSummary,challengeWeek} from './workout-attendance.mjs';
const row=s=>s.exists?s.data():null;
const postId=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const reasons=new Set(['privacy','harassment','unsafe_advice','spam','other']);
function checkCommunity(a,owner){
 if(!a||a.ownerKey!==owner||a.active!==true||a.adultConfirmed!==true||a.termsAccepted!==true||a.privacyAccepted!==true||a.consentVersion!=='v1'||a.communityConsent!==true)fail(403,'community_consent_required');
}
const blocks=(a,b)=>digest([a,b]);
function blockRecord(value,id,owner){
 if(!value)return null;
 if(value.owner!==owner||!postId(value.blocked)||value.blocked===owner||blocks(owner,value.blocked)!==id||
    !validInt(value.at,0,Number.MAX_SAFE_INTEGER)||!validInt(value.revision??1,1)||
    (value.active!==undefined&&typeof value.active!=='boolean'))fail(503,'block_integrity_error');
 return {...value,active:value.active!==false,revision:value.revision??1};
}
function blockView(b,id){return {id,revision:b.revision,at:b.at}}
function blockOwner(a,owner){if(!a||a.ownerKey!==owner||!validInt(a.revision,1))fail(404,'account_not_found')}
const states=['pending_review','published','reported','hidden','withdrawn'];
const hasImage=p=>p.kind!=='text';
export function validCommunityCaption(value,withImage){
 return typeof value==='string'&&value.length<=300&&(withImage||value.trim().length>0)&&
  !/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/u.test(value);
}
function postView(p,viewer,cheered=false){
 const count=p.cheers??0;
 if(!postId(p.id)||!validInt(p.revision,1)||!validInt(p.createdAt,0,Number.MAX_SAFE_INTEGER)||
    !validCommunityCaption(p.caption,hasImage(p))||!validInt(count,0,1_000_000_000))fail(503,'publication_integrity_error');
 return {id:p.id,caption:p.caption,revision:p.revision,createdAt:p.createdAt,hasImage:hasImage(p),mine:p.owner===viewer,cheers:count,cheered,...(p.attendanceDate!==undefined?{attendanceSummary:true}:{})};
}
/** Publication is a separate revocable grant, not a public storage URL or copy. All reads recheck photo and account. */
export class RuntimeMediaPublication{
 #db;#objects;#clock;#moderator;#attendanceEnabled;
 constructor(db,{objects,verifyModerator,clock=()=>Date.now(),attendanceEnabled=false}){
  if(typeof db?.runTransaction!=='function'||typeof objects?.get!=='function'||typeof verifyModerator!=='function')throw Error('Publication dependencies required');
  this.#db=db;this.#objects=objects;this.#clock=clock;this.#moderator=verifyModerator;this.#attendanceEnabled=attendanceEnabled===true;
 }
 #post(id){if(!postId(id))fail(400,'invalid_post_id');return this.#db.doc('runtimePublications/'+id)}
 #block(a,b){return this.#db.doc('runtimeCommunityBlocks/'+blocks(a,b))}
 #reaction(post,owner){return this.#db.doc('runtimeCommunityReactions/'+digest([post,owner]))}
 async #isModerator(uid){
  if(await this.#moderator(uid)!==true)return false;
  const owner=ownerKey(uid),a=row(await accountRef(this.#db,owner).get());
  return !!a&&a.ownerKey===owner&&a.active===true&&a.adultConfirmed===true&&a.termsAccepted===true&&a.privacyAccepted===true&&a.consentVersion==='v1';
 }
 async role(uid){return {moderator:await this.#isModerator(uid)}}
 async #source(tx,p,account){
  checkCommunity(account,p.owner);
  if((account.communityEpoch??0)!==p.communityEpoch)fail(404,'publication_not_found');
  if(!hasImage(p)){
   if(p.photoId!==null)fail(503,'publication_integrity_error');
   if(p.attendanceDate!==undefined){
    if(!this.#attendanceEnabled||p.caption!==attendanceSummary())fail(404,'publication_not_found');
    const receipt=row(await tx.get(attendanceRef(this.#db,p.owner,p.attendanceDate)));
    assertShareableAttendance(account,p.owner,receipt,p.attendanceDate,p.challengeEpoch);
   }
   return null;
  }
  assertPhotoAccount(account,p.owner,{read:true});
  const image=row(await tx.get(photoRef(this.#db,p.photoId)));
  assertReadyPhoto(image,p.owner,p.photoId);
  if(image.revision!==p.photoRevision||image.generation!==p.photoGeneration||(account.photoEpoch??0)!==p.photoEpoch)fail(404,'publication_not_found');
  return image;
 }
 async consent(uid,input){
  if(!exact(input,['version','accepted','expectedRevision'])||input.version!=='v1'||typeof input.accepted!=='boolean'||!validInt(input.expectedRevision,1))fail(400,'invalid_community_consent');
  const owner=ownerKey(uid),ref=accountRef(this.#db,owner);
  return this.#db.runTransaction(async tx=>{
   const a=row(await tx.get(ref));if(!a||a.ownerKey!==owner||!validInt(a.revision,1))fail(404,'account_not_found');
   if(input.accepted)checkCommunity({...a,communityConsent:true},owner);
   if(a.revision!==input.expectedRevision)fail(409,'account_revision_conflict');
   const revision=a.revision+1;
   // Epoch prevents previously published posts from silently returning after consent is restored.
   const epoch=(a.communityEpoch??0)+(a.communityConsent===input.accepted?0:1);
   tx.set(ref,{...a,communityConsent:input.accepted,communityEpoch:epoch,
    ...(!input.accepted?{challengeConsent:false,challengeEpoch:(a.challengeEpoch??0)+(a.challengeConsent===true?1:0)}:{}),revision});
   return {revision,communityConsent:input.accepted};
  });
 }
 async submit(uid,input){
  if(!exact(input,['requestKey','photoId','photoRevision','caption','publicConsent'])||!requestKey(input.requestKey)||
    input.publicConsent!==true)fail(400,'invalid_publication');
  const withImage=photoId(input.photoId)&&validInt(input.photoRevision,1);
  if(!withImage&&(input.photoId!==null||input.photoRevision!==null))fail(400,'invalid_publication');
  if(!validCommunityCaption(input.caption,withImage))fail(400,'invalid_publication');
  const owner=ownerKey(uid),id=digest(['publication',owner,input.requestKey]),ref=this.#post(id),aRef=accountRef(this.#db,owner);
  const fingerprint=digest([input.photoId,input.photoRevision,input.caption]);
  return this.#db.runTransaction(async tx=>{
   const [a,s]=await Promise.all([tx.get(aRef),tx.get(ref)]),account=row(a),old=row(s);
   checkCommunity(account,owner);
   let photo=null;
   if(withImage){
    assertPhotoAccount(account,owner,{read:true});photo=row(await tx.get(photoRef(this.#db,input.photoId)));
    assertReadyPhoto(photo,owner,input.photoId);
    if(photo.revision!==input.photoRevision||photo.purpose!=='progress')fail(409,'photo_not_publishable');
   }
   if(old){if(old.owner!==owner||old.fingerprint!==fingerprint)fail(409,'publication_conflict');return {id,state:old.state,revision:old.revision,replay:true}}
   const now=this.#clock(),day=new Date(now).toISOString().slice(0,10),quotaRef=this.#db.doc('runtimeCommunityPostDays/'+digest([owner,day]));
   const quota=row(await tx.get(quotaRef))??{count:0};
   if(!validInt(quota.count,0,5)||quota.count>=5)fail(429,'community_post_limit');
   const post={id,owner,kind:withImage?'photo':'text',photoId:photo?.id??null,photoRevision:photo?.revision??null,photoGeneration:photo?.generation??null,
     communityEpoch:account.communityEpoch??0,photoEpoch:account.photoEpoch??0,
     caption:input.caption,fingerprint,state:'pending_review',revision:1,createdAt:now,cheers:0};
   tx.set(quotaRef,{count:quota.count+1});tx.set(ref,post);return {id,state:post.state,revision:1};
  });
 }
 async submitSummary(uid,input){
  if(!this.#attendanceEnabled)fail(503,'challenge_disabled');
  if(!exact(input,['requestKey','date','publicConsent'])||!requestKey(input.requestKey)||typeof input.date!=='string'||input.publicConsent!==true)
   fail(400,'invalid_publication');
  const owner=ownerKey(uid),id=digest(['publication',owner,input.requestKey]),ref=this.#post(id);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),week=challengeWeek(now);
   if(!week.dates.includes(input.date)||input.date>week.today)fail(400,'invalid_attendance_date');
   const [a,s,d]=await Promise.all([tx.get(accountRef(this.#db,owner)),tx.get(ref),tx.get(attendanceRef(this.#db,owner,input.date))]);
   const account=row(a),old=row(s),receipt=row(d);
   checkCommunity(account,owner);
   const challengeEpoch=account.challengeEpoch??0;
   assertShareableAttendance(account,owner,receipt,input.date,challengeEpoch);
   const fingerprint=digest(['attendance',input.date,challengeEpoch]);
   if(old){if(old.owner!==owner||old.fingerprint!==fingerprint)fail(409,'publication_conflict');return {id,state:old.state,revision:old.revision,replay:true}}
   const quotaRef=this.#db.doc('runtimeCommunityPostDays/'+digest([owner,new Date(now).toISOString().slice(0,10)]));
   const sharedRef=this.#db.doc('runtimeAttendanceShares/'+digest([owner,input.date,challengeEpoch]));
   const [q,shared]=await Promise.all([tx.get(quotaRef),tx.get(sharedRef)]),quota=row(q)??{count:0};
   if(shared.exists)fail(409,'attendance_already_shared');
   if(!validInt(quota.count,0,5)||quota.count>=5)fail(429,'community_post_limit');
   const post={id,owner,kind:'text',photoId:null,photoRevision:null,photoGeneration:null,communityEpoch:account.communityEpoch??0,
    photoEpoch:account.photoEpoch??0,challengeEpoch,attendanceDate:input.date,caption:attendanceSummary(),fingerprint,state:'pending_review',revision:1,createdAt:now,cheers:0};
   tx.set(quotaRef,{count:quota.count+1});tx.set(sharedRef,{postId:id});tx.set(ref,post);return {id,state:post.state,revision:1};
  });
 }
 async review(uid,input){
  if(!exact(input,['postId','expectedRevision','decision'])||!validInt(input.expectedRevision,1)||!['approve','hide'].includes(input.decision))fail(400,'invalid_review');
  if(!await this.#isModerator(uid))fail(403,'moderator_required');
  const ref=this.#post(input.postId),moderator=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   const [post,moderatorAccount]=await Promise.all([tx.get(ref),tx.get(accountRef(this.#db,moderator))]);
   const p=row(post),actor=row(moderatorAccount);
   if(!actor||actor.ownerKey!==moderator||actor.active!==true||actor.adultConfirmed!==true||actor.termsAccepted!==true||actor.privacyAccepted!==true||actor.consentVersion!=='v1')fail(403,'moderator_required');
   if(!p||p.owner===moderator||p.revision!==input.expectedRevision||!['pending_review','reported'].includes(p.state))fail(409,'publication_review_conflict');
   if(input.decision==='approve'){
    const account=row(await tx.get(accountRef(this.#db,p.owner)));
    await this.#source(tx,p,account);
   }
   const revision=p.revision+1,state=input.decision==='approve'?'published':'hidden';
   tx.set(ref,{...p,state,revision,reviewedAt:this.#clock()});
   tx.set(this.#db.doc('runtimeCommunityAudit/'+digest([p.id,revision])),{postId:p.id,revision,moderator,decision:input.decision,at:this.#clock()});
   return {id:p.id,state,revision};
  });
 }
 async #visible(tx,viewer,id){
  const p=row(await tx.get(this.#post(id)));if(!p||p.state!=='published')fail(404,'publication_not_found');
  const [v,a,b1,b2,reaction]=await Promise.all([tx.get(accountRef(this.#db,viewer)),tx.get(accountRef(this.#db,p.owner)),tx.get(this.#block(viewer,p.owner)),tx.get(this.#block(p.owner,viewer)),tx.get(this.#reaction(id,viewer))]);
  let image;
  try{checkCommunity(row(v),viewer);image=await this.#source(tx,p,row(a));}catch{fail(404,'publication_not_found')}
  if(blockRecord(row(b1),blocks(viewer,p.owner),viewer)?.active||blockRecord(row(b2),blocks(p.owner,viewer),p.owner)?.active)fail(404,'publication_not_found');
  return {p,image,cheered:reaction.exists};
 }
 async read(uid,id,{includeImage=false}={}){
  const viewer=ownerKey(uid),result=await this.#db.runTransaction(tx=>this.#visible(tx,viewer,id));
  const {p,image,cheered}=result,view=postView(p,viewer,cheered);
  if(!includeImage||!image)return view;
  const bytes=await this.#objects.get(image.objectName,image.generation,image.bytes);
  if(!Buffer.isBuffer(bytes)||bytes.length!==image.bytes||imageHash(bytes)!==image.sha256)fail(503,'photo_integrity_error');
  const next=await this.#db.runTransaction(tx=>this.#visible(tx,viewer,id));
  if(next.p.revision!==p.revision)fail(404,'publication_not_found');
  return {...postView(next.p,viewer,next.cheered),imageBase64:bytes.toString('base64')};
 }
 async react(uid,input){
  if(!exact(input,['postId','active'])||typeof input.active!=='boolean')fail(400,'invalid_reaction');
  const viewer=ownerKey(uid),ref=this.#post(input.postId),reaction=this.#reaction(input.postId,viewer);
  return this.#db.runTransaction(async tx=>{
   const {p,cheered}=await this.#visible(tx,viewer,input.postId);
   if(p.owner===viewer)fail(400,'self_reaction');
   const count=p.cheers??0;
   if(!validInt(count,0,1_000_000_000))fail(503,'publication_integrity_error');
   if(cheered===input.active)return {cheered,cheers:count};
   const next=count+(input.active?1:-1);
   if(!validInt(next,0,1_000_000_000))fail(503,'publication_integrity_error');
   if(input.active)tx.set(reaction,{postId:p.id,owner:viewer,createdAt:this.#clock()});
   else tx.delete(reaction);
   // Reactions do not change moderation revision.
   tx.set(ref,{...p,cheers:next});
   return {cheered:input.active,cheers:next};
  });
 }
 #page(input){
  if(!exact(input,['cursor','limit'])||!validInt(input.limit,1,30)||
   (input.cursor!==null&&(!exact(input.cursor,['at','id'])||!validInt(input.cursor.at,0,Number.MAX_SAFE_INTEGER)||!postId(input.cursor.id))))fail(400,'invalid_publication_page');
  return input;
 }
 async #query(states,input){
  let q=this.#db.collection('runtimePublications').where('state','in',states).orderBy('createdAt','desc').orderBy('id','asc');
  if(input.cursor)q=q.startAfter(input.cursor.at,input.cursor.id);
  const page=await q.limit(input.limit).get(),last=page.docs.at(-1)?.data();
  return {docs:page.docs,cursor:page.size===input.limit&&last?{at:last.createdAt,id:last.id}:null};
 }
 async feed(uid,input){
  const viewer=ownerKey(uid);this.#page(input);
  checkCommunity(row(await accountRef(this.#db,viewer).get()),viewer);
  const page=await this.#query(['published'],input),items=[];
  for(const d of page.docs){
   try{items.push(await this.read(uid,d.id))}catch(e){if(e?.code!=='publication_not_found')throw e}
  }
  return {items,cursor:page.cursor};
 }
 async mine(uid,input){
  const owner=ownerKey(uid);this.#page(input);
  return this.#db.runTransaction(async tx=>{
   const a=row(await tx.get(accountRef(this.#db,owner)));
   if(!a||a.ownerKey!==owner)fail(404,'account_not_found');
   let q=this.#db.collection('runtimePublications').where('owner','==',owner).orderBy('createdAt','desc').orderBy('id','asc');
   if(input.cursor)q=q.startAfter(input.cursor.at,input.cursor.id);
   const page=await tx.get(q.limit(input.limit)),last=page.docs.at(-1)?.data(),items=[];
   for(const d of page.docs){
    const p=d.data();if(p.owner!==owner||!states.includes(p.state))continue;
    let sourceReady=false;
    if(p.state!=='withdrawn')try{await this.#source(tx,p,a);sourceReady=true}catch{/* withdrawal remains available */}
    items.push({id:p.id,revision:p.revision,state:p.state,createdAt:p.createdAt,
      caption:sourceReady?p.caption:'',hasImage:sourceReady&&hasImage(p),sourceReady,...(sourceReady&&p.attendanceDate!==undefined?{attendanceSummary:true}:{})});
   }
   return {items,cursor:page.size===input.limit&&last?{at:last.createdAt,id:last.id}:null};
  });
 }
 async queue(uid,input){
  if(!await this.#isModerator(uid))fail(403,'moderator_required');
  const moderator=ownerKey(uid);this.#page(input);
  const page=await this.#query(['pending_review','reported'],input),items=[];
  for(const d of page.docs){
   const p=d.data();if(p.owner!==moderator)items.push({id:p.id,revision:p.revision,state:p.state,createdAt:p.createdAt});
  }
  if(!await this.#isModerator(uid))fail(403,'moderator_required');
  return {items,cursor:page.cursor};
 }
 async reviewRead(uid,id){
  if(!await this.#isModerator(uid))fail(403,'moderator_required');
  const owner=ownerKey(uid),ref=this.#post(id);
  const load=()=>this.#db.runTransaction(async tx=>{
   const p=row(await tx.get(ref));
   if(!p||p.owner===owner||!['pending_review','reported'].includes(p.state))fail(404,'publication_not_found');
   const account=row(await tx.get(accountRef(this.#db,p.owner))),image=await this.#source(tx,p,account);
   const reports=await tx.get(this.#db.collection('runtimeCommunityReports').where('postId','==',id).limit(30));
   const reportReasons=[...new Set(reports.docs.map(d=>d.data().reason))].filter(r=>reasons.has(r)).sort();
   return {p,image,reportReasons};
  });
  const {p,image}=await load();let bytes=null;
  if(image){
   bytes=await this.#objects.get(image.objectName,image.generation,image.bytes);
   if(!Buffer.isBuffer(bytes)||bytes.length!==image.bytes||imageHash(bytes)!==image.sha256)fail(503,'photo_integrity_error');
  }
  if(!await this.#isModerator(uid))fail(403,'moderator_required');
  const current=await load();if(current.p.revision!==p.revision)fail(409,'publication_review_conflict');
  return {id,caption:p.caption,revision:p.revision,hasImage:hasImage(p),reportReasons:current.reportReasons,...(p.attendanceDate!==undefined?{attendanceSummary:true}:{}),
    ...(bytes?{imageBase64:bytes.toString('base64')}:{})};
 }
 async withdraw(uid,input){
  if(!exact(input,['postId','expectedRevision'])||!validInt(input.expectedRevision,1))fail(400,'invalid_withdrawal');
  const owner=ownerKey(uid),ref=this.#post(input.postId);
  return this.#db.runTransaction(async tx=>{
   const p=row(await tx.get(ref));if(!p||p.owner!==owner)fail(404,'publication_not_found');
   if(p.state==='withdrawn')return {id:p.id,state:p.state,revision:p.revision};
   if(p.revision!==input.expectedRevision)fail(409,'publication_conflict');
   const revision=p.revision+1;
   tx.set(ref,{id:p.id,owner,state:'withdrawn',revision,createdAt:p.createdAt,fingerprint:p.fingerprint,withdrawnAt:this.#clock()});
   return {id:p.id,state:'withdrawn',revision};
  });
 }
 async report(uid,input){
  if(!exact(input,['postId','reason'])||!reasons.has(input.reason))fail(400,'invalid_report');
  const viewer=ownerKey(uid),ref=this.#post(input.postId),report=this.#db.doc('runtimeCommunityReports/'+digest([viewer,input.postId]));
  return this.#db.runTransaction(async tx=>{
   const existing=await tx.get(report);if(existing.exists)return {reported:true,replay:true};
   const {p}=await this.#visible(tx,viewer,input.postId);if(p.owner===viewer)fail(400,'self_report');
   tx.set(report,{postId:p.id,reporter:viewer,reason:input.reason,at:this.#clock()});
   tx.set(ref,{...p,state:'reported',revision:p.revision+1});
   return {reported:true};
  });
 }
 async block(uid,input){
  if((!exact(input,['postId'])&&!exact(input,['postId','includeBlock']))||!postId(input.postId)||(input.includeBlock!==undefined&&input.includeBlock!==true))fail(400,'invalid_block');
  const viewer=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   // New blocks require a visible post. A repeated request may confirm an already-owned active block.
   const p=row(await tx.get(this.#post(input.postId)));
   if(!p||!postId(p.owner))fail(404,'publication_not_found');
   if(p.owner===viewer)fail(400,'self_block');
   const account=row(await tx.get(accountRef(this.#db,viewer)));checkCommunity(account,viewer);
   const ref=this.#block(viewer,p.owner),prior=blockRecord(row(await tx.get(ref)),ref.id,viewer);
   if(prior?.active){
    if(prior.sourcePostId!==input.postId)fail(404,'publication_not_found');
    return {blocked:true,...(input.includeBlock?{block:blockView(prior,ref.id)}:{})};
   }
   const {p:visible}=await this.#visible(tx,viewer,input.postId);
   if(visible.owner!==p.owner)fail(409,'publication_conflict');
   const revision=(prior?.revision??0)+1,now=this.#clock();
   if(!validInt(revision,1)||!validInt(now,0,Number.MAX_SAFE_INTEGER))fail(503,'block_integrity_error');
   const next={owner:viewer,blocked:p.owner,at:now,active:true,revision,sourcePostId:input.postId};
   tx.set(ref,next);
   return {blocked:true,...(input.includeBlock?{block:blockView(next,ref.id)}:{})};
  });
 }
 async blocked(uid,input){
  if(!exact(input,['cursor','limit'])||!validInt(input.limit,1,30)||(input.cursor!==null&&!postId(input.cursor)))fail(400,'invalid_block_page');
  const owner=ownerKey(uid);
  // Keep dependency-free policy tests loadable; the existing Admin SDK is needed only for the live query.
  const {FieldPath}=await import('firebase-admin/firestore');
  return this.#db.runTransaction(async tx=>{
   blockOwner(row(await tx.get(accountRef(this.#db,owner))),owner);
   // Owner-scoped pagination over both active blocks and revision tombstones; no target identifiers returned.
   let q=this.#db.collection('runtimeCommunityBlocks').where('owner','==',owner).orderBy(FieldPath.documentId());
   if(input.cursor)q=q.startAfter(input.cursor);
   const page=await tx.get(q.limit(input.limit)),items=[];
   for(const d of page.docs){
    const b=blockRecord(d.data(),d.id,owner);
    if(b.active)items.push(blockView(b,d.id));
   }
   return {items,cursor:page.size===input.limit?page.docs.at(-1).id:null};
  });
 }
 async unblock(uid,input){
  if(!exact(input,['blockId','expectedRevision'])||!postId(input.blockId)||!validInt(input.expectedRevision,1))fail(400,'invalid_unblock');
  const owner=ownerKey(uid),ref=this.#db.doc('runtimeCommunityBlocks/'+input.blockId);
  return this.#db.runTransaction(async tx=>{
   const [a,s]=await Promise.all([tx.get(accountRef(this.#db,owner)),tx.get(ref)]);blockOwner(row(a),owner);
   const raw=row(s);
   if(!raw||raw.owner!==owner)fail(404,'block_not_found');
   const b=blockRecord(raw,ref.id,owner);
   if(!b.active&&b.revision===input.expectedRevision+1)return {id:ref.id,revision:b.revision,active:false};
   if(!b.active||b.revision!==input.expectedRevision)fail(409,'block_revision_conflict');
   const revision=b.revision+1;
   if(!validInt(revision,1))fail(503,'block_integrity_error');
   tx.set(ref,{owner:b.owner,blocked:b.blocked,at:b.at,active:false,revision});
   return {id:ref.id,revision,active:false};
  });
 }
}
