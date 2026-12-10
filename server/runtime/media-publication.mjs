import {digest,ownerKey,requestKey,validInt,exact,fail} from './runtime-contract.mjs';
import {accountRef,photoRef,photoId,assertPhotoAccount,assertReadyPhoto} from './private-media.mjs';
import {imageHash} from './private-image.mjs';
const row=s=>s.exists?s.data():null;
const postId=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const reasons=new Set(['privacy','harassment','unsafe_advice','spam','other']);
function checkCommunity(a,owner){
 if(!a||a.ownerKey!==owner||a.active!==true||a.adultConfirmed!==true||a.termsAccepted!==true||a.privacyAccepted!==true||a.consentVersion!=='v1'||a.communityConsent!==true)fail(403,'community_consent_required');
}
const blocks=(a,b)=>digest([a,b]);
/** Publication is a separate revocable grant, not a public storage URL or copy. All reads recheck photo and account. */
export class RuntimeMediaPublication{
 #db;#objects;#clock;#moderator;
 constructor(db,{objects,verifyModerator,clock=()=>Date.now()}){
  if(typeof db?.runTransaction!=='function'||typeof objects?.get!=='function'||typeof verifyModerator!=='function')throw Error('Publication dependencies required');
  this.#db=db;this.#objects=objects;this.#clock=clock;this.#moderator=verifyModerator;
 }
 #post(id){if(!postId(id))fail(400,'invalid_post_id');return this.#db.doc('runtimePublications/'+id)}
 #block(a,b){return this.#db.doc('runtimeCommunityBlocks/'+blocks(a,b))}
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
   tx.set(ref,{...a,communityConsent:input.accepted,communityEpoch:epoch,revision});
   return {revision,communityConsent:input.accepted};
  });
 }
 async submit(uid,input){
  if(!exact(input,['requestKey','photoId','photoRevision','caption','publicConsent'])||!requestKey(input.requestKey)||!photoId(input.photoId)||
    !validInt(input.photoRevision,1)||input.publicConsent!==true||typeof input.caption!=='string'||input.caption.length>300||/[\u0000-\u001f\u007f]/.test(input.caption))fail(400,'invalid_publication');
  const owner=ownerKey(uid),id=digest(['publication',owner,input.requestKey]),ref=this.#post(id),aRef=accountRef(this.#db,owner),pRef=photoRef(this.#db,input.photoId);
  const fingerprint=digest([input.photoId,input.photoRevision,input.caption]);
  return this.#db.runTransaction(async tx=>{
   const [a,p,s]=await Promise.all([tx.get(aRef),tx.get(pRef),tx.get(ref)]);const account=row(a),photo=row(p),old=row(s);
   checkCommunity(account,owner);assertPhotoAccount(account,owner,{read:true});assertReadyPhoto(photo,owner,input.photoId);
   if(photo.revision!==input.photoRevision||photo.purpose!=='progress')fail(409,'photo_not_publishable');
   if(old){if(old.owner!==owner||old.fingerprint!==fingerprint)fail(409,'publication_conflict');return {id,state:old.state,revision:old.revision,replay:true}}
   const post={id,owner,photoId:photo.id,photoRevision:photo.revision,photoGeneration:photo.generation,communityEpoch:account.communityEpoch??0,photoEpoch:account.photoEpoch??0,
     caption:input.caption,fingerprint,state:'pending_review',revision:1,createdAt:this.#clock()};
   tx.set(ref,post);return {id,state:post.state,revision:1};
  });
 }
 async review(uid,input){
  if(!exact(input,['postId','expectedRevision','decision'])||!validInt(input.expectedRevision,1)||!['approve','hide'].includes(input.decision))fail(400,'invalid_review');
  if(await this.#moderator(uid)!==true)fail(403,'moderator_required');
  const ref=this.#post(input.postId),moderator=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   const p=row(await tx.get(ref));if(!p||p.owner===moderator||p.revision!==input.expectedRevision||!['pending_review','reported'].includes(p.state))fail(409,'publication_review_conflict');
   const [a,photo]=await Promise.all([tx.get(accountRef(this.#db,p.owner)),tx.get(photoRef(this.#db,p.photoId))]);const account=row(a),image=row(photo);
   if(input.decision==='approve'){
    checkCommunity(account,p.owner);assertPhotoAccount(account,p.owner,{read:true});assertReadyPhoto(image,p.owner,p.photoId);
    if(image.revision!==p.photoRevision||image.generation!==p.photoGeneration||(account.communityEpoch??0)!==p.communityEpoch||(account.photoEpoch??0)!==p.photoEpoch)fail(409,'photo_changed');
   }
   const revision=p.revision+1,state=input.decision==='approve'?'published':'hidden';
   tx.set(ref,{...p,state,revision,reviewedAt:this.#clock()});
   tx.set(this.#db.doc('runtimeCommunityAudit/'+digest([p.id,revision])),{postId:p.id,revision,moderator,decision:input.decision,at:this.#clock()});
   return {id:p.id,state,revision};
  });
 }
 async #visible(tx,viewer,id){
  const p=row(await tx.get(this.#post(id)));if(!p||p.state!=='published')fail(404,'publication_not_found');
  const [v,a,i,b1,b2]=await Promise.all([tx.get(accountRef(this.#db,viewer)),tx.get(accountRef(this.#db,p.owner)),tx.get(photoRef(this.#db,p.photoId)),tx.get(this.#block(viewer,p.owner)),tx.get(this.#block(p.owner,viewer))]);
  const account=row(a),image=row(i);
  try{checkCommunity(row(v),viewer);checkCommunity(account,p.owner);assertPhotoAccount(account,p.owner,{read:true});assertReadyPhoto(image,p.owner,p.photoId);}catch{fail(404,'publication_not_found')}
  if(b1.exists||b2.exists||image.revision!==p.photoRevision||image.generation!==p.photoGeneration||(account.communityEpoch??0)!==p.communityEpoch||(account.photoEpoch??0)!==p.photoEpoch)fail(404,'publication_not_found');
  return {p,image};
 }
 async read(uid,id,{includeImage=false}={}){
  const viewer=ownerKey(uid),result=await this.#db.runTransaction(tx=>this.#visible(tx,viewer,id));
  const {p,image}=result;
  const view={id,caption:p.caption,revision:p.revision,createdAt:p.createdAt};
  if(!includeImage)return view;
  const bytes=await this.#objects.get(image.objectName,image.generation,image.bytes);
  if(!Buffer.isBuffer(bytes)||bytes.length!==image.bytes||imageHash(bytes)!==image.sha256)fail(503,'photo_integrity_error');
  await this.#db.runTransaction(async tx=>{const next=await this.#visible(tx,viewer,id);if(next.p.revision!==p.revision)fail(404,'publication_not_found')});
  return {...view,imageBase64:bytes.toString('base64')};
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
 async queue(uid,input){
  if(await this.#moderator(uid)!==true)fail(403,'moderator_required');
  const moderator=ownerKey(uid);this.#page(input);
  const page=await this.#query(['pending_review','reported'],input),items=[];
  for(const d of page.docs){
   const p=d.data();if(p.owner!==moderator)items.push({id:p.id,revision:p.revision,state:p.state,createdAt:p.createdAt});
  }
  if(await this.#moderator(uid)!==true)fail(403,'moderator_required');
  return {items,cursor:page.cursor};
 }
 async reviewRead(uid,id){
  if(await this.#moderator(uid)!==true)fail(403,'moderator_required');
  const owner=ownerKey(uid),ref=this.#post(id);
  const load=()=>this.#db.runTransaction(async tx=>{
   const p=row(await tx.get(ref));
   if(!p||p.owner===owner||!['pending_review','reported'].includes(p.state))fail(404,'publication_not_found');
   const [a,i]=await Promise.all([tx.get(accountRef(this.#db,p.owner)),tx.get(photoRef(this.#db,p.photoId))]);
   const account=row(a),image=row(i);
   checkCommunity(account,p.owner);assertPhotoAccount(account,p.owner,{read:true});assertReadyPhoto(image,p.owner,p.photoId);
   if(image.revision!==p.photoRevision||image.generation!==p.photoGeneration||(account.communityEpoch??0)!==p.communityEpoch||(account.photoEpoch??0)!==p.photoEpoch)fail(404,'publication_not_found');
   return {p,image};
  });
  const {p,image}=await load(),bytes=await this.#objects.get(image.objectName,image.generation,image.bytes);
  if(!Buffer.isBuffer(bytes)||bytes.length!==image.bytes||imageHash(bytes)!==image.sha256)fail(503,'photo_integrity_error');
  if(await this.#moderator(uid)!==true)fail(403,'moderator_required');
  const current=await load();if(current.p.revision!==p.revision)fail(409,'publication_review_conflict');
  return {id,caption:p.caption,revision:p.revision,imageBase64:bytes.toString('base64')};
 }
 async withdraw(uid,input){
  if(!exact(input,['postId','expectedRevision'])||!validInt(input.expectedRevision,1))fail(400,'invalid_withdrawal');
  const owner=ownerKey(uid),ref=this.#post(input.postId);
  return this.#db.runTransaction(async tx=>{
   const p=row(await tx.get(ref));if(!p||p.owner!==owner)fail(404,'publication_not_found');
   if(p.state==='withdrawn')return {id:p.id,state:p.state,revision:p.revision};
   if(p.revision!==input.expectedRevision)fail(409,'publication_conflict');
   const revision=p.revision+1;
   tx.set(ref,{id:p.id,owner,state:'withdrawn',revision,fingerprint:p.fingerprint,withdrawnAt:this.#clock()});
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
  if(!exact(input,['postId'])||!postId(input.postId))fail(400,'invalid_block');
  const viewer=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   const {p}=await this.#visible(tx,viewer,input.postId);if(p.owner===viewer)fail(400,'self_block');
   tx.set(this.#block(viewer,p.owner),{owner:viewer,blocked:p.owner,at:this.#clock()});
   return {blocked:true};
  });
 }
}
