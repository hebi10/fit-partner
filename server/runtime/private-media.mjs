import {digest,ownerKey,validInt,exact,requestKey,fail} from './runtime-contract.mjs';
import {decodePhotoInput,imageHash,MAX_IMAGE_BYTES} from './private-image.mjs';
const idPattern=/^[a-f0-9]{64}$/;
const generationPattern=/^[1-9][0-9]{0,29}$/;
export const photoId=v=>typeof v==='string'&&idPattern.test(v);
const validGeneration=v=>typeof v==='string'&&generationPattern.test(v);
const maxPhotos=100,maxBytes=200*1024*1024;
export function assertPhotoAccount(a,owner,{read=false}={}){
  if(!a||a.ownerKey!==owner||!validInt(a.revision,1)||a.active!==true||a.adultConfirmed!==true||a.termsAccepted!==true||
    a.privacyAccepted!==true||a.healthDataAccepted!==true||a.consentVersion!=='v1')fail(403,'photo_consent_required');
  if(read&&a.photoConsent!==true)fail(403,'photo_consent_required');
}
function rowData(s){return s.exists?s.data():null}
export const photoRef=(db,id)=>{if(!photoId(id))fail(400,'invalid_photo_id');return db.doc('runtimePhotos/'+id)};
export const accountRef=(db,owner)=>db.doc('runtimeAccounts/'+owner);
const objectName=(owner,id)=>'runtime-private/v1/'+owner+'/'+id+'.png';
const allowedPurpose=new Set(['progress','meal']);
export function assertReadyPhoto(row,owner,id){
  if(!row||row.owner!==owner||row.id!==id||row.state!=='ready'||!validInt(row.revision,1)||
    !photoId(row.sha256)||!validGeneration(row.generation)||!allowedPurpose.has(row.purpose)||
    row.objectName!==objectName(owner,id)||!validInt(row.bytes,1,MAX_IMAGE_BYTES))fail(404,'photo_not_found');
}
function validMemo(v){return typeof v==='string'&&v.length<=200&&!/[\u0000-\u001f\u007f-\u009f]/.test(v)}
function memoRevision(row){const revision=row.memoRevision??1;if(!validInt(revision,1))fail(503,'photo_memo_integrity');return revision}
function publicPhoto(row){return {id:row.id,purpose:row.purpose,revision:row.revision,date:row.date,width:row.width,height:row.height,state:row.state,...(typeof row.memo==='string'?{memo:row.memo}:{}),...(row.memoRevision!==undefined?{memoRevision:memoRevision(row)}:{})};}
function localDate(v){
 if(typeof v!=='string'||!/^\d{4}-\d{2}-\d{2}$/.test(v))fail(400,'invalid_photo_date');
 const n=Date.parse(v+'T00:00:00Z');if(!Number.isFinite(n)||new Date(n).toISOString().slice(0,10)!==v)fail(400,'invalid_photo_date');
 return v;
}
/** Explicit private consent. General health/AI consent does not automatically allow photo storage. */
export class RuntimePrivateMedia{
 #db;#objects;#clock;
 constructor(db,{objects,clock=()=>Date.now()}={}){
  if(typeof db?.runTransaction!=='function'||typeof objects?.put!=='function'||typeof objects?.get!=='function'||typeof objects?.remove!=='function')throw Error('Private object adapter required');
  this.#db=db;this.#objects=objects;this.#clock=clock;
 }
 async consent(uid,input){
  if(!exact(input,['version','accepted','expectedRevision'])||input.version!=='v1'||typeof input.accepted!=='boolean'||!validInt(input.expectedRevision,1))fail(400,'invalid_photo_consent');
  const owner=ownerKey(uid),ref=accountRef(this.#db,owner);
  return this.#db.runTransaction(async tx=>{
   const a=rowData(await tx.get(ref));
   if(input.accepted)assertPhotoAccount(a,owner);
   else if(!a||a.ownerKey!==owner||!validInt(a.revision,1))fail(404,'account_not_found');
   if(a.revision!==input.expectedRevision)fail(409,'account_revision_conflict');
   const revision=a.revision+1;tx.set(ref,{...a,photoConsent:input.accepted,photoEpoch:(a.photoEpoch??0)+(a.photoConsent===input.accepted?0:1),revision});
   return {revision,photoConsent:input.accepted};
  });
 }
 async upload(uid,input){
  if((!exact(input,['requestKey','purpose','date','imageBase64','storageConsent'])&&!exact(input,['requestKey','purpose','date','imageBase64','storageConsent','memo']))||!requestKey(input.requestKey)||!allowedPurpose.has(input.purpose)||input.storageConsent!==true)fail(400,'invalid_photo_request');
  const owner=ownerKey(uid),id=digest(['photo',owner,input.requestKey]),ref=photoRef(this.#db,id),aRef=accountRef(this.#db,owner),quotaRef=this.#db.doc('runtimePhotoQuota/'+owner);
  const date=localDate(input.date),image=decodePhotoInput(input.imageBase64);
  const memo=input.memo;
  if(memo!==undefined&&!validMemo(memo))fail(400,'invalid_photo_memo');
  // Preserve the old request fingerprint for clients that did not send a memo.
  const fingerprint=digest(memo===undefined?[image.sha256,input.purpose,date]:[image.sha256,input.purpose,date,memo]);
  const reservation=await this.#db.runTransaction(async tx=>{
   const [a,p,q]=await Promise.all([tx.get(aRef),tx.get(ref),tx.get(quotaRef)]);const account=rowData(a),old=rowData(p),quota=rowData(q)??{count:0,bytes:0};
   assertPhotoAccount(account,owner,{read:true});
   if(old){
    if(old.owner!==owner||old.fingerprint!==fingerprint)fail(409,'photo_request_conflict');
    if(old.state==='ready')return {replay:true,row:old};
    fail(409,'photo_reconciliation_required');
   }
   if(!validInt(quota.count,0,maxPhotos)||!validInt(quota.bytes,0,maxBytes)||quota.count>=maxPhotos||quota.bytes+image.bytes.length>maxBytes)fail(429,'photo_capacity_limit');
   const row={id,owner,revision:1,state:'staging',purpose:input.purpose,date,bytes:image.bytes.length,width:image.width,height:image.height,sha256:image.sha256,
    objectName:objectName(owner,id),accountRevision:account.revision,fingerprint,createdAt:this.#clock(),...(memo===undefined?{}:{memo})};
   tx.set(ref,row);tx.set(quotaRef,{count:quota.count+1,bytes:quota.bytes+row.bytes});
   return {replay:false,row};
  });
  if(reservation.replay)return {...publicPhoto(reservation.row),replay:true};
  // Durable staging reservation first. Unknown upload results remain hidden and consume capacity.
  let generation;
  try{generation=await this.#objects.put(reservation.row.objectName,image.bytes,image.sha256);}
  catch{fail(503,'photo_reconciliation_required')}
  if(!validGeneration(generation))fail(503,'photo_reconciliation_required');
  return this.#db.runTransaction(async tx=>{
   const [a,p]=await Promise.all([tx.get(aRef),tx.get(ref)]);const account=rowData(a),row=rowData(p);
   if(!row||row.state!=='staging'||row.owner!==owner||row.fingerprint!==fingerprint)fail(503,'photo_reconciliation_required');
   let eligible=true;
   try{assertPhotoAccount(account,owner,{read:true});eligible=account.revision===row.accountRevision;}catch{eligible=false}
   const next={...row,generation,state:eligible?'ready':'deleting',revision:row.revision+1};
   tx.set(ref,next);
   return eligible?{...publicPhoto(next),replay:false}:{id,state:'deleting',requiresCleanup:true};
  });
 }
 /** Memo metadata is private and independently versioned: do not invalidate the immutable image
  * publication grant, image fingerprint, or already consumed AI analysis request.
  */
 async editMemo(uid,input){
  if(!exact(input,['photoId','expectedRevision','expectedMemoRevision','memo'])||!validInt(input.expectedRevision,1)||
     !validInt(input.expectedMemoRevision,1)||!validMemo(input.memo))fail(400,'invalid_photo_memo_request');
  const owner=ownerKey(uid),ref=photoRef(this.#db,input.photoId),aRef=accountRef(this.#db,owner);
  return this.#db.runTransaction(async tx=>{
   const [a,p]=await Promise.all([tx.get(aRef),tx.get(ref)]);
   assertPhotoAccount(rowData(a),owner,{read:true});const r=rowData(p);assertReadyPhoto(r,owner,input.photoId);
   const version=memoRevision(r);
   if(r.revision!==input.expectedRevision||version!==input.expectedMemoRevision)fail(409,'photo_memo_conflict');
   if((r.memo??'')===input.memo)return publicPhoto(r);
   if(!validInt(version+1,1))fail(503,'photo_memo_integrity');
   const next={...r,memo:input.memo,memoRevision:version+1};
   tx.set(ref,next);return publicPhoto(next);
  });
 }
 async read(uid,id){
  const owner=ownerKey(uid),ref=photoRef(this.#db,id),aRef=accountRef(this.#db,owner);
  const snapshot=await this.#db.runTransaction(async tx=>{
   const [a,p]=await Promise.all([tx.get(aRef),tx.get(ref)]);
   const account=rowData(a);assertPhotoAccount(account,owner,{read:true});const r=rowData(p);assertReadyPhoto(r,owner,id);return {row:r,epoch:account.photoEpoch??0};
  });
  const row=snapshot.row;
  const bytes=await this.#objects.get(row.objectName,row.generation,row.bytes);
  if(!Buffer.isBuffer(bytes)||bytes.length!==row.bytes||imageHash(bytes)!==row.sha256)fail(503,'photo_integrity_error');
  await this.#db.runTransaction(async tx=>{
   const [a,p]=await Promise.all([tx.get(aRef),tx.get(ref)]);
   const account=rowData(a);assertPhotoAccount(account,owner,{read:true});const r=rowData(p);assertReadyPhoto(r,owner,id);
   if((account.photoEpoch??0)!==snapshot.epoch||r.revision!==row.revision||r.generation!==row.generation||memoRevision(r)!==memoRevision(row))fail(409,'photo_changed');
  });
  return {...publicPhoto(row),imageBase64:bytes.toString('base64')};
 }
 async list(uid){
  const owner=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   const account=rowData(await tx.get(accountRef(this.#db,owner)));
   if(!account||account.ownerKey!==owner)fail(404,'account_not_found');
   // Deletion metadata remains available, but private memo requires current photo consent.
   const query=this.#db.collection('runtimePhotos').where('owner','==',owner).where('state','in',['staging','ready','deleting']).limit(101);
   const results=await tx.get(query);
   if(results.size>100)fail(503,'photo_capacity_integrity_error');
   let mayRead=false;
   try{assertPhotoAccount(account,owner,{read:true});mayRead=true}catch{/* deletion metadata remains available */}
   return results.docs.map(d=>{
    const photo=publicPhoto(d.data());
    if(!mayRead){delete photo.memo;delete photo.memoRevision;}
    return photo;
   }).sort((a,b)=>b.date.localeCompare(a.date)||a.id.localeCompare(b.id));
  });
 }
 async remove(uid,id,expectedRevision){
  if(!validInt(expectedRevision,1))fail(400,'invalid_photo_revision');
  const owner=ownerKey(uid),ref=photoRef(this.#db,id),quotaRef=this.#db.doc('runtimePhotoQuota/'+owner),aRef=accountRef(this.#db,owner);
  // Owners can delete after consent withdrawal or subscription expiry. No active entitlement required.
  const row=await this.#db.runTransaction(async tx=>{
   const [a,p]=await Promise.all([tx.get(aRef),tx.get(ref)]);const account=rowData(a),r=rowData(p);
   if(!account||account.ownerKey!==owner||!r||r.owner!==owner)fail(404,'photo_not_found');
   if(r.state==='deleted')return r;
   if(r.revision!==expectedRevision)fail(409,'photo_revision_conflict');
   if(!['ready','deleting'].includes(r.state)||!validGeneration(r.generation))fail(409,'photo_reconciliation_required');
   if(r.state==='deleting')return r;
   const next={...r,state:'deleting',revision:r.revision+1};tx.set(ref,next);return next;
  });
  if(row.state==='deleted')return {id,state:'deleted',revision:row.revision};
  // Deleting state immediately blocks private read and every publication. Physical delete is retryable.
  try{await this.#objects.remove(row.objectName,row.generation);}catch{return {id,state:'deleting',revision:row.revision,requiresCleanup:true}}
  return this.#db.runTransaction(async tx=>{
   const [p,q]=await Promise.all([tx.get(ref),tx.get(quotaRef)]);const r=rowData(p),quota=rowData(q);
   if(r?.state==='deleted')return {id,state:'deleted',revision:r.revision};
   if(!r||r.owner!==owner||r.state!=='deleting'||r.generation!==row.generation||!quota||!validInt(quota.count,1,maxPhotos)||!validInt(quota.bytes,r.bytes,maxBytes))fail(503,'photo_reconciliation_required');
   const revision=r.revision+1;tx.set(ref,{id,owner,state:'deleted',revision,deletedAt:this.#clock(),fingerprint:r.fingerprint});
   tx.set(quotaRef,{count:quota.count-1,bytes:quota.bytes-r.bytes});
   return {id,state:'deleted',revision};
  });
 }
}
/** GCS server adapter. No public ACL, download token or signed URL. Exact object generation only.
 * Hosting must supply a project-bound private bucket with public access prevention and retention reviewed.
 */
export function createPrivateObjectStore(bucket){
 if(typeof bucket?.file!=='function')throw Error('Private bucket required');
 const checkedName=n=>{if(typeof n!=='string'||!/^runtime-private\/v1\/[a-f0-9]{64}\/[a-f0-9]{64}\.png$/.test(n))throw Error('Invalid private object');return n};
 const checkedGeneration=g=>{if(!validGeneration(g))throw Error('Invalid generation');return g};
 return {
  async put(name,bytes,sha256){
   const file=bucket.file(checkedName(name));
   await file.save(bytes,{resumable:false,validation:'crc32c',preconditionOpts:{ifGenerationMatch:0},metadata:{contentType:'image/png',cacheControl:'private, no-store',metadata:{sha256}}});
   const [meta]=await file.getMetadata();
   if(!validGeneration(meta.generation)||meta.metadata?.sha256!==sha256||Number(meta.size)!==bytes.length)throw Error('Object metadata mismatch');
   return meta.generation;
  },
  async get(name,generation,expectedBytes){
   const file=bucket.file(checkedName(name),{generation:checkedGeneration(generation)});
   const [meta]=await file.getMetadata();if(Number(meta.size)!==expectedBytes||!validInt(expectedBytes,1,MAX_IMAGE_BYTES))throw Error('Object size mismatch');
   const [bytes]=await file.download({validation:'crc32c'});return bytes;
  },
  async remove(name,generation){
   const file=bucket.file(checkedName(name),{generation:checkedGeneration(generation)});
   try{await file.delete({ifGenerationMatch:generation});}catch(e){if(Number(e?.code)!==404)throw e}
  }
 };
}
