import {digest,exact,fail,ownerKey,validInt} from './runtime-contract.mjs';

const phases=['records','activity','publications','interactions','photos','review'];
const BLOCKERS=new Set(['none','settling','ai_reconciliation','photo_reconciliation','storage_unavailable','final_review']);
const QUIET_MS=2*60*1000;
const BATCH=20;
const row=s=>s.exists?s.data():null;
const hex=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
function view(job){
 if(!job)return {state:'none',phase:null,requestedAt:null,blocker:'none'};
 if(!phases.includes(job.phase)||!validInt(job.requestedAt,0,Number.MAX_SAFE_INTEGER)||!BLOCKERS.has(job.blocker))fail(503,'privacy_integrity');
 return {state:job.phase==='review'?'review_required':'pending',phase:job.phase,requestedAt:job.requestedAt,blocker:job.blocker};
}
/** Account-scoped deletion request and bounded primary-data cleanup.
 * Never claims final deletion: settlement/audit retention, orphan storage, other devices and
 * identity removal require a separately verified operational process.
 */
export class RuntimeAccountPrivacy{
 #db;#clock;#media;
 constructor(db,{clock=()=>Date.now(),media=null}={}){
  if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function'||typeof db?.collection!=='function')throw Error('Privacy database required');
  this.#db=db;this.#clock=clock;this.#media=media;
 }
 #refs(uid){
  const owner=ownerKey(uid);
  return {owner,a:this.#db.doc('runtimeAccounts/'+owner),j:this.#db.doc('runtimeAccountDeletion/'+owner)};
 }
 #checked(a,j,owner){
  if(!a||a.ownerKey!==owner||!validInt(a.revision,1)||!j||j.owner!==owner||a.active!==false||a.deletionRequested!==true)fail(409,'privacy_request_missing');
  view(j);return j;
 }
 async assertOpen(uid){
  const {j}=this.#refs(uid);
  if((await j.get()).exists)fail(403,'account_deletion_pending');
 }
 async status(uid){
  const {owner,a,j}=this.#refs(uid);
  return this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(j)]),job=row(y);
   if(!job)return view(null);
   return view(this.#checked(row(x),job,owner));
  });
 }
 async request(uid,input){
  if(!exact(input,['expectedRevision','confirmation'])||!validInt(input.expectedRevision,1)||input.confirmation!=='DELETE_ACCOUNT')fail(400,'privacy_confirmation_required');
  const {owner,a,j}=this.#refs(uid);
  return this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(j)]),account=row(x),old=row(y);
   if(old)return view(this.#checked(account,old,owner));
   if(!account||account.ownerKey!==owner||account.active!==true||!validInt(account.revision,1))fail(403,'account_required');
   if(account.revision!==input.expectedRevision)fail(409,'account_revision_conflict');
   const requestedAt=this.#clock(),revision=account.revision+1;
   if(!validInt(requestedAt,0,Number.MAX_SAFE_INTEGER-QUIET_MS)||!validInt(revision,1))fail(503,'privacy_integrity');
   const next={...account,active:false,deletionRequested:true,revision,healthDataAccepted:false,externalAiAccepted:false,
    photoConsent:false,recordSyncConsent:false,communityConsent:false,challengeConsent:false};
   for(const field of ['photoEpoch','communityEpoch','challengeEpoch']){
    const value=(account[field]??0)+1;if(!validInt(value,1))fail(503,'privacy_integrity');next[field]=value;
   }
   const job={owner,phase:'records',requestedAt,blocker:'settling'};
   tx.set(a,next);tx.set(j,job);return view(job);
  });
 }
 #query(collection,field,owner){return this.#db.collection(collection).where(field,'==',owner).limit(BATCH)}
 async #owned(tx,collection,field,owner){
  const q=await tx.get(this.#query(collection,field,owner));
  if(q.docs.some(d=>d.data()[field]!==owner))fail(503,'privacy_integrity');
  return q.docs;
 }
 #save(tx,ref,job,phase,blocker='none'){
  const next={...job,phase,blocker};tx.set(ref,next);return view(next);
 }
 async advance(uid){
  const {owner,a,j}=this.#refs(uid);
  // Photo objects require external generation-conditional deletion, outside a Firestore transaction.
  const result=await this.#db.runTransaction(async tx=>{
   const [x,y,ai]=await Promise.all([tx.get(a),tx.get(j),tx.get(this.#db.doc('runtimeAiOwners/'+owner))]);
   const job=this.#checked(row(x),row(y),owner);
   if(job.phase==='review')return {status:view(job)};
   if(this.#clock()<job.requestedAt+QUIET_MS)return {status:this.#save(tx,j,job,job.phase,'settling')};
   if(row(ai)?.active!=null)return {status:this.#save(tx,j,job,job.phase,'ai_reconciliation')};
   if(job.phase==='records'){
    const backup=this.#db.doc('runtimeRecordBackups/'+owner),draft=this.#db.doc('runtimeRecordSyncDrafts/'+owner);
    const [b,d,parts,staged]=await Promise.all([tx.get(backup),tx.get(draft),
     tx.get(backup.collection('runtimeSyncBackupParts').limit(33)),tx.get(draft.collection('runtimeSyncDraftParts').limit(33))]);
    if((b.exists&&b.data().owner!==owner)||(d.exists&&d.data().owner!==owner)||parts.size>32||staged.size>32||
       [...parts.docs,...staged.docs].some(p=>p.data().owner!==owner))fail(503,'privacy_integrity');
    for(const part of [...parts.docs,...staged.docs])tx.delete(part.ref);
    tx.delete(backup);tx.delete(draft);tx.delete(this.#db.doc('runtimeProfiles/'+owner));tx.delete(this.#db.doc('runtimeActivePlans/'+owner));
    return {status:this.#save(tx,j,job,'activity')};
   }
   if(job.phase==='activity'){
    const lists=await Promise.all([
     this.#owned(tx,'runtimePlans','ownerKey',owner),this.#owned(tx,'runtimeReports','ownerKey',owner),
     this.#owned(tx,'runtimeWorkoutAttempts','owner',owner),this.#owned(tx,'runtimeWorkoutAttendance','owner',owner)]);
    const docs=lists.flat();
    for(const doc of docs)tx.delete(doc.ref);
    return {status:this.#save(tx,j,job,docs.length?'activity':'publications')};
   }
   if(job.phase==='publications'){
    const posts=await this.#owned(tx,'runtimePublications','owner',owner);
    if(!posts.length)return {status:this.#save(tx,j,job,'interactions')};
    const post=posts[0];if(!hex(post.id)||post.data().id!==post.id)fail(503,'privacy_integrity');
    const lists=await Promise.all([
     this.#owned(tx,'runtimeCommunityReactions','postId',post.id),this.#owned(tx,'runtimeCommunityReports','postId',post.id),
     this.#owned(tx,'runtimeAttendanceShares','postId',post.id)]);
    const related=lists.flat();
    for(const doc of related)tx.delete(doc.ref);
    if(lists.every(docs=>docs.length<BATCH))tx.delete(post.ref);
    else{
     // No raw caption or photo pointer survives while associated rows are being removed.
     const p=post.data();tx.set(post.ref,{id:post.id,owner,state:'withdrawn',revision:p.revision,createdAt:p.createdAt,withdrawnAt:this.#clock()});
    }
    return {status:this.#save(tx,j,job,'publications')};
   }
   if(job.phase==='interactions'){
    const lists=await Promise.all([this.#owned(tx,'runtimeCommunityBlocks','owner',owner),
     this.#owned(tx,'runtimeCommunityBlocks','blocked',owner),this.#owned(tx,'runtimeCommunityReactions','owner',owner)]);
    const reactions=lists[2],posts=new Map();
    for(const d of reactions){
     const id=d.data().postId;if(!hex(id))fail(503,'privacy_integrity');
     if(!posts.has(id))posts.set(id,await tx.get(this.#db.doc('runtimePublications/'+id)));
    }
    const counts=new Map();
    for(const d of reactions){const id=d.data().postId;counts.set(id,(counts.get(id)??0)+1)}
    for(const [id,p] of posts){
     if(!p.exists)continue;
     const value=p.data();
     if(value.state==='withdrawn')continue;
     const count=value.cheers??0,n=counts.get(id);
     if(!validInt(count,n,1_000_000_000))fail(503,'privacy_integrity');
     tx.set(p.ref,{...value,cheers:count-n});
    }
    const unique=new Map(lists.flat().map(d=>[d.ref.path,d]));
    for(const doc of unique.values())tx.delete(doc.ref);
    // Reports filed about others and moderation/audit evidence are retained for reviewed reconciliation.
    return {status:this.#save(tx,j,job,unique.size?'interactions':'photos')};
   }
   if(job.phase==='photos'){
    const photos=await this.#owned(tx,'runtimePhotos','owner',owner);
    if(!photos.length){
     tx.delete(this.#db.doc('runtimePhotoQuota/'+owner));
     return {status:this.#save(tx,j,job,'review','final_review')};
    }
    // Prefer known-deleted or known-generation rows; never guess an object generation.
    const photo=photos.find(d=>d.data().state==='deleted')??photos.find(d=>['ready','deleting'].includes(d.data().state));
    if(!photo)return {status:this.#save(tx,j,job,'photos','photo_reconciliation')};
    const p=photo.data();if(!hex(photo.id)||p.id!==photo.id||!validInt(p.revision,1))fail(503,'privacy_integrity');
    if(p.state==='deleted'){tx.delete(photo.ref);return {status:this.#save(tx,j,job,'photos')}}
    if(!this.#media)return {status:this.#save(tx,j,job,'photos','storage_unavailable')};
    return {photo:{id:photo.id,revision:p.revision}};
   }
   fail(503,'privacy_integrity');
  });
  if(result.status)return result.status;
  let removed=false;
  try{const p=await this.#media.remove(uid,result.photo.id,result.photo.revision);removed=p.state==='deleted'}catch{/* keep retryable; no data logged */}
  return this.#db.runTransaction(async tx=>{
   const ref=this.#db.doc('runtimePhotos/'+result.photo.id);
   const [x,y,p]=await Promise.all([tx.get(a),tx.get(j),tx.get(ref)]);
   const job=this.#checked(row(x),row(y),owner);
   if(job.phase!=='photos')return view(job);
   if(!p.exists)return this.#save(tx,j,job,'photos');
   const data=p.data();if(data.owner!==owner||data.id!==ref.id)fail(503,'privacy_integrity');
   if(data.state==='deleted'){tx.delete(ref);return this.#save(tx,j,job,'photos')}
   return this.#save(tx,j,job,'photos',removed?'photo_reconciliation':'storage_unavailable');
  });
 }
}
