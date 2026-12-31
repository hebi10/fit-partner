import {createCipheriv,createDecipheriv,randomBytes} from 'node:crypto';
import {digest,exact,fail,ownerKey,requestKey,validInt} from './runtime-contract.mjs';

export const MAX_SYNC_ENTRIES=256;
export const MAX_SYNC_BYTES=384*1024;
export const SYNC_HTTP_LIMIT=MAX_SYNC_BYTES+8192;
export const BULK_SYNC_ENTRIES=4000,BULK_SYNC_BYTES=2*1024*1024,BULK_SYNC_PARTS=32;
const DRAFT_MS=15*60*1000;
const kinds=new Set(['checkin','meal','workout','session','report-selection','report-archive']);
const states=new Set(['COMPLETE','SAFETY_STOP','ABORTED']);
const date=v=>typeof v==='string'&&/^\d{4}-\d{2}-\d{2}$/.test(v)&&Number.isFinite(Date.parse(v+'T00:00:00Z'))&&new Date(Date.parse(v+'T00:00:00Z')).toISOString().slice(0,10)===v;
const period=v=>typeof v==='string'&&(/^(day:\d{4}-\d{2}-\d{2}|week:\d{4}-W\d{2}|month:\d{4}-\d{2})$/.test(v));
const identity=(kind,id)=>typeof id==='string'&&(
 kind==='checkin'?date(id):
 kind==='report-selection'?period(id):
 kind==='report-archive'?/^[a-f0-9]{64}$/.test(id):
 kind==='session'?/^[A-Za-z0-9_-]{8,80}-\d{4}-\d{2}-\d{2}$/.test(id):
 /^[A-Za-z0-9_-]{8,80}$/.test(id));
const keys={
 checkin:['schema','date','zone','weight','sleep','condition','water'],
 meal:['schema','id','date','zone','type','name','amount','nutrition'],
 workout:['schema','id','date','zone','exercise','plannedSets','outcome','sets'],
 session:['schema','date','zone','state'],
 'report-selection':['schema','period','fingerprint','factIds'],
 'report-archive':['schema','metrics']
};
function boundedJson(v,depth=0){
 if(depth>8)return false;
 if(v===null||typeof v==='boolean')return true;
 if(typeof v==='string')return v.length<=14000;
 if(typeof v==='number')return Number.isFinite(v)&&Math.abs(v)<=Number.MAX_SAFE_INTEGER;
 if(Array.isArray(v))return v.length<=256&&v.every(x=>boundedJson(x,depth+1));
 if(typeof v==='object')return Object.keys(v).length<=48&&Object.entries(v).every(([k,x])=>/^[A-Za-z][A-Za-z0-9]{0,50}$/.test(k)&&boundedJson(x,depth+1));
 return false;
}
/** Backup is user-reported data, NEVER trusted exercise completion or entitlement evidence. */
export function validateSyncEntries(entries,{bulk=false}={}){
 if(!Array.isArray(entries)||entries.length>(bulk?BULK_SYNC_ENTRIES:MAX_SYNC_ENTRIES))fail(413,'record_backup_capacity');
 const ids=new Set();
 for(const e of entries){
  if(!exact(e,['kind','id','value'])||!kinds.has(e.kind)||!identity(e.kind,e.id))fail(422,'invalid_backup_record');
  const k=e.kind+'|'+e.id;if(ids.has(k))fail(422,'duplicate_backup_record');ids.add(k);
  if(e.value===null)continue; // durable deletion marker; no raw deleted value
  if(typeof e.value!=='string'||Buffer.byteLength(e.value)>12000)fail(422,'invalid_backup_record');
  let v;try{v=JSON.parse(e.value)}catch{fail(422,'invalid_backup_record')}
  if(!exact(v,keys[e.kind])||v.schema!==1||!boundedJson(v))fail(422,'invalid_backup_record');
  if(['checkin','meal','workout','session'].includes(e.kind)&&(!date(v.date)||typeof v.zone!=='string'||v.zone.length>100))fail(422,'invalid_backup_record');
  if((e.kind==='checkin'&&v.date!==e.id)||(['meal','workout'].includes(e.kind)&&v.id!==e.id)||
     (e.kind==='report-selection'&&v.period!==e.id))fail(422,'invalid_backup_record');
  if(e.kind==='session'){
   let s;try{s=JSON.parse(v.state)}catch{fail(422,'invalid_backup_record')}
   if(!s||s.schema!==1||s.planId!==e.id||!e.id.endsWith('-'+v.date)||!states.has(s.phase)||!boundedJson(s)||
      !Array.isArray(s.completed)||s.completed.length>6)fail(422,'invalid_backup_record');
  }
 }
 const normalized=entries.map(e=>({kind:e.kind,id:e.id,value:e.value})).sort((a,b)=>(a.kind+'|'+a.id).localeCompare(b.kind+'|'+b.id,'en'));
 const bytes=Buffer.from(JSON.stringify(normalized),'utf8');
 if(bytes.length>(bulk?BULK_SYNC_BYTES:MAX_SYNC_BYTES)){bytes.fill(0);fail(413,'record_backup_capacity')}
 return {entries:normalized,bytes};
}
function assertOwner(a,owner){
 if(!a||a.ownerKey!==owner||!validInt(a.revision,1))fail(404,'account_not_found');
}
function health(a){return a.active===true&&a.adultConfirmed===true&&a.termsAccepted===true&&a.privacyAccepted===true&&
 a.healthDataAccepted===true&&a.consentVersion==='v1'}
function allowed(a,owner){assertOwner(a,owner);if(!health(a)||a.recordSyncConsent!==true)fail(403,'record_backup_consent_required')}
// Explicit, fresh-authenticated export via the privacy runtime does not require backup
// or AI consent. This cannot mutate, restore or re-enable synchronization.
function exportAllowed(a,owner){assertOwner(a,owner);if(a.active!==true)fail(403,'account_required')}
function data(s){return s.exists?s.data():null}
function metadata(a,b,owner){
 assertOwner(a,owner);
 if(b&&(b.owner!==owner||!validInt(b.revision,1)||!validInt(b.epoch,0)||typeof b.exists!=='boolean'||
    !validInt(b.count,0,b.layout===2?BULK_SYNC_ENTRIES:MAX_SYNC_ENTRIES)||(!b.exists&&b.count!==0)||
    (b.layout!==undefined&&(b.layout!==2||!b.exists||!validInt(b.pages,1,BULK_SYNC_PARTS)))))fail(503,'record_backup_integrity');
 return {consent:health(a)&&a.recordSyncConsent===true,accountRevision:a.revision,revision:b?.revision??0,
  epoch:b?.epoch??0,exists:b?.exists??false,count:b?.count??0};
}
function aad(owner,revision,epoch,version){return Buffer.from(JSON.stringify(['fp-record-sync-v1',owner,revision,epoch,version]),'utf8')}
function partAad(kind,owner,revision,epoch,version,index,draftId=null){
 return Buffer.from(JSON.stringify(['fp-record-sync-v2',kind,owner,revision,epoch,version,index,draftId]),'utf8');
}
const keyOf=e=>e.kind+'|'+e.id;
const partId=i=>'part-'+String(i).padStart(2,'0');
function expectMeta(input){
 if(!validInt(input.expectedAccountRevision,1)||!validInt(input.expectedRevision)||!validInt(input.expectedEpoch))fail(400,'invalid_record_backup_request');
}
function sameMeta(meta,input,{exportOnly=false}={}){
 if(!exportOnly&&!meta.consent)fail(403,'record_backup_consent_required');
 if(meta.accountRevision!==input.expectedAccountRevision||meta.revision!==input.expectedRevision||meta.epoch!==input.expectedEpoch)
  fail(409,'record_backup_changed');
}
/** Split a validated full snapshot into bounded transport/storage units. No record is truncated. */
export function partitionSyncEntries(entries){
 const validated=validateSyncEntries(entries,{bulk:true});validated.bytes.fill(0);
 const parts=[];let batch=[],size=2;
 for(const entry of validated.entries){
  const cost=Buffer.byteLength(JSON.stringify(entry))+(batch.length?1:0);
  if(batch.length&&(batch.length===MAX_SYNC_ENTRIES||size+cost>MAX_SYNC_BYTES)){
   parts.push(batch);batch=[];size=2;
  }
  size+=Buffer.byteLength(JSON.stringify(entry))+(batch.length?1:0);batch.push(entry);
 }
 if(batch.length||!parts.length)parts.push(batch);
 if(parts.length>BULK_SYNC_PARTS)fail(413,'record_backup_capacity');
 return parts;
}
export class RuntimeRecordSync{
 #db;#key;#version;#clock;
 constructor(db,{keyVersion,readKey,clock=()=>Date.now()}={}){
  if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function'||typeof readKey!=='function'||
    typeof keyVersion!=='string'||!/^[A-Za-z0-9_-]{1,40}$/.test(keyVersion))fail(503,'record_backup_key_required');
  this.#db=db;this.#key=readKey;this.#version=keyVersion;this.#clock=clock;
 }
 #refs(uid){const owner=ownerKey(uid);return {owner,a:this.#db.doc('runtimeAccounts/'+owner),b:this.#db.doc('runtimeRecordBackups/'+owner)}}
 async #withKey(version,fn){
  let key;
  try{
   const loaded=await this.#key(version);
   if(!Buffer.isBuffer(loaded)||loaded.length!==32)fail(503,'record_backup_key_required');
   key=Buffer.from(loaded);
   return fn(key);
  }finally{key?.fill(0)}
 }
 #chunks(b){return b.collection('runtimeSyncBackupParts')}
 #draft(owner){return this.#db.doc('runtimeRecordSyncDrafts/'+owner)}
 #parts(d){return d.collection('runtimeSyncDraftParts')}
 async #docs(tx,collection){
  const q=await tx.get(collection.limit(BULK_SYNC_PARTS+1));
  if(q.size>BULK_SYNC_PARTS)fail(503,'record_backup_integrity');return q.docs;
 }
 #draftView(d){return {draftId:d.id,next:d.next,parts:d.parts}}
 #checkDraft(d,owner,id,meta){
  if(!d||d.owner!==owner||d.id!==id||!requestKey(d.id))fail(409,'record_sync_draft_changed');
  sameMeta(meta,d);
  if(!validInt(d.parts,1,BULK_SYNC_PARTS)||!validInt(d.next,0,d.parts)||!validInt(d.patchCount,1,BULK_SYNC_ENTRIES)||
     !validInt(d.targetCount,1,BULK_SYNC_ENTRIES)||!validInt(d.count,0,d.patchCount)||!validInt(d.bytes,0,BULK_SYNC_BYTES)||
     !validInt(d.expiresAt,1,Number.MAX_SAFE_INTEGER)||d.expiresAt<=this.#clock())fail(409,'record_sync_draft_changed');
 }
 async #seal(entries,additional){
  const snapshot=validateSyncEntries(entries);
  try{
   return await this.#withKey(this.#version,key=>{
    const nonce=randomBytes(12),c=createCipheriv('aes-256-gcm',key,nonce);
    c.setAAD(additional(this.#version));
    return {nonce,ciphertext:Buffer.concat([c.update(snapshot.bytes),c.final()]),tag:c.getAuthTag(),keyVersion:this.#version,
     count:snapshot.entries.length,bytes:snapshot.bytes.length};
   });
  }finally{snapshot.bytes.fill(0)}
 }
 async #open(row,additional){
  try{
   if(!row||!Buffer.isBuffer(row.ciphertext)||row.ciphertext.length<1||row.ciphertext.length>MAX_SYNC_BYTES||
      !Buffer.isBuffer(row.nonce)||row.nonce.length!==12||!Buffer.isBuffer(row.tag)||row.tag.length!==16||
      typeof row.keyVersion!=='string'||!/^[A-Za-z0-9_-]{1,40}$/.test(row.keyVersion)||!validInt(row.count,0,MAX_SYNC_ENTRIES))
    fail(503,'record_backup_integrity');
   return await this.#withKey(row.keyVersion,key=>{
    const d=createDecipheriv('aes-256-gcm',key,row.nonce);d.setAAD(additional(row.keyVersion));d.setAuthTag(row.tag);
    const raw=Buffer.concat([d.update(row.ciphertext),d.final()]);
    try{
     if(row.bytes!==undefined&&row.bytes!==raw.length)fail(503,'record_backup_integrity');
     const snapshot=validateSyncEntries(JSON.parse(raw.toString('utf8')));
     snapshot.bytes.fill(0);
     if(snapshot.entries.length!==row.count)fail(503,'record_backup_integrity');
     return snapshot.entries;
    }finally{raw.fill(0)}
   });
  }catch{fail(503,'record_backup_unavailable')}
 }
 async #openChunk(s,owner,meta,index){
  if(!s||s.owner!==owner||s.revision!==meta.revision||s.epoch!==meta.epoch||s.index!==index)fail(503,'record_backup_integrity');
  return this.#open(s,v=>partAad('backup',owner,meta.revision,meta.epoch,v,index));
 }
 async #snapshot(backup,docs,owner,meta){
  if(!meta.exists){if(docs.length)fail(503,'record_backup_integrity');return []}
  if(backup.layout!==2){
   if(docs.length)fail(503,'record_backup_integrity');
   return this.#open(backup,v=>aad(owner,meta.revision,meta.epoch,v));
  }
  if(docs.length!==backup.pages)fail(503,'record_backup_integrity');
  const map=new Map(docs.map(d=>[d.id,d.data()])),all=[];
  for(let i=0;i<backup.pages;i++)all.push(...await this.#openChunk(map.get(partId(i)),owner,meta,i));
  const checked=validateSyncEntries(all,{bulk:true});checked.bytes.fill(0);
  if(checked.entries.length!==meta.count)fail(503,'record_backup_integrity');
  return checked.entries;
 }
 async manifest(uid){return this.#manifest(uid,false)}
 async exportManifest(uid){return this.#manifest(uid,true)}
 async #manifest(uid,exportOnly){
  const {owner,a,b}=this.#refs(uid);
  return this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(b)]),account=data(x),backup=data(y);
   (exportOnly?exportAllowed:allowed)(account,owner);const meta=metadata(account,backup,owner);
   return {...meta,pages:meta.exists?(backup.layout===2?backup.pages:1):0};
  });
 }
 async readPage(uid,input){return this.#readPage(uid,input,false)}
 async exportPage(uid,input){return this.#readPage(uid,input,true)}
 async #readPage(uid,input,exportOnly){
  if(!exact(input,['expectedAccountRevision','expectedRevision','expectedEpoch','index'])||!validInt(input.index,0,BULK_SYNC_PARTS-1))fail(400,'invalid_record_backup_request');
  expectMeta(input);
  const {owner,a,b}=this.#refs(uid);
  const result=await this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(b)]),account=data(x),backup=data(y);
   (exportOnly?exportAllowed:allowed)(account,owner);const meta=metadata(account,backup,owner);sameMeta(meta,input,{exportOnly});
   const pages=meta.exists?(backup.layout===2?backup.pages:1):0;
   if(input.index>=pages)fail(404,'record_backup_page_not_found');
   let entries;
   if(backup.layout===2){
    const chunk=data(await tx.get(this.#chunks(b).doc(partId(input.index))));
    entries=await this.#openChunk(chunk,owner,meta,input.index);
   }else entries=await this.#open(backup,v=>aad(owner,meta.revision,meta.epoch,v));
   return {...meta,index:input.index,pages,entries};
  });
  sameMeta(exportOnly?await this.exportManifest(uid):await this.status(uid),input,{exportOnly});return result;
 }
 async beginPatch(uid,input){
  if(!exact(input,['expectedAccountRevision','expectedRevision','expectedEpoch','requestKey','parts','patchCount','targetCount'])||
    !requestKey(input.requestKey)||!validInt(input.parts,1,BULK_SYNC_PARTS)||!validInt(input.patchCount,1,BULK_SYNC_ENTRIES)||
    !validInt(input.targetCount,1,BULK_SYNC_ENTRIES)||input.parts>input.patchCount||input.patchCount>input.targetCount)
   fail(400,'invalid_record_sync_draft');
  expectMeta(input);
  const {owner,a,b}=this.#refs(uid),draft=this.#draft(owner);
  return this.#db.runTransaction(async tx=>{
   const [x,y,z,docs]=await Promise.all([tx.get(a),tx.get(b),tx.get(draft),this.#docs(tx,this.#parts(draft))]);
   const account=data(x),backup=data(y),old=data(z);
   allowed(account,owner);const meta=metadata(account,backup,owner);sameMeta(meta,input);
   if(input.targetCount<meta.count)fail(409,'record_backup_deletion_marker_required');
   if(old?.id===input.requestKey){
    this.#checkDraft(old,owner,input.requestKey,meta);
    if(old.parts!==input.parts||old.patchCount!==input.patchCount||old.targetCount!==input.targetCount)fail(409,'record_sync_draft_changed');
    return this.#draftView(old);
   }
   // A new explicit apply can supersede an abandoned draft, but never the committed backup.
   if(old&&old.owner!==owner)fail(503,'record_backup_integrity');
   const next={owner,id:input.requestKey,expectedAccountRevision:meta.accountRevision,expectedRevision:meta.revision,expectedEpoch:meta.epoch,
    parts:input.parts,patchCount:input.patchCount,targetCount:input.targetCount,next:0,count:0,bytes:0,expiresAt:this.#clock()+DRAFT_MS};
   for(const doc of docs)tx.delete(doc.ref);
   tx.set(draft,next);return this.#draftView(next);
  });
 }
 async stagePatch(uid,input){
  if(!exact(input,['draftId','index','entries'])||!requestKey(input.draftId)||!validInt(input.index,0,BULK_SYNC_PARTS-1))fail(400,'invalid_record_sync_draft');
  const {owner,a,b}=this.#refs(uid),draft=this.#draft(owner),ref=this.#parts(draft).doc(partId(input.index));
  const validated=validateSyncEntries(input.entries),count=validated.entries.length,bytes=validated.bytes.length;
  validated.bytes.fill(0);
  if(!count)fail(400,'invalid_record_sync_draft');
  return this.#db.runTransaction(async tx=>{
   const [x,y,z,p]=await Promise.all([tx.get(a),tx.get(b),tx.get(draft),tx.get(ref)]);
   const account=data(x),meta=metadata(account,data(y),owner),d=data(z),old=data(p);
   allowed(account,owner);this.#checkDraft(d,owner,input.draftId,meta);
   if(input.index<d.next){
    if(old?.owner!==owner||old.draftId!==d.id||old.index!==input.index)fail(409,'record_sync_draft_changed');
    const prior=await this.#open(old,v=>partAad('draft',owner,meta.revision,meta.epoch,v,input.index,d.id));
    if(digest(prior)!==digest(validated.entries))fail(409,'record_sync_draft_changed');
    return this.#draftView(d);
   }
   if(input.index!==d.next||input.index>=d.parts||old||d.count+count>d.patchCount||d.bytes+bytes>BULK_SYNC_BYTES+BULK_SYNC_PARTS*2)
    fail(409,'record_sync_draft_changed');
   const sealed=await this.#seal(validated.entries,v=>partAad('draft',owner,meta.revision,meta.epoch,v,input.index,d.id));
   const next={...d,next:d.next+1,count:d.count+count,bytes:d.bytes+bytes};
   tx.set(ref,{...sealed,owner,draftId:d.id,index:input.index});tx.set(draft,next);return this.#draftView(next);
  });
 }
 async discardPatch(uid,input){
  if(!exact(input,['draftId'])||!requestKey(input.draftId))fail(400,'invalid_record_sync_draft');
  const {owner,a}=this.#refs(uid),draft=this.#draft(owner);
  return this.#db.runTransaction(async tx=>{
   const [x,z,parts]=await Promise.all([tx.get(a),tx.get(draft),this.#docs(tx,this.#parts(draft))]);
   assertOwner(data(x),owner);const d=data(z);
   if(!d)return {discarded:false};
   if(d.owner!==owner||d.id!==input.draftId)fail(409,'record_sync_draft_changed');
   for(const part of parts)tx.delete(part.ref);tx.delete(draft);return {discarded:true};
  });
 }
 async commitPatch(uid,input){
  if(!exact(input,['draftId'])||!requestKey(input.draftId))fail(400,'invalid_record_sync_draft');
  const {owner,a,b}=this.#refs(uid),draft=this.#draft(owner);
  return this.#db.runTransaction(async tx=>{
   const [x,y,z,chunks,parts]=await Promise.all([tx.get(a),tx.get(b),tx.get(draft),this.#docs(tx,this.#chunks(b)),this.#docs(tx,this.#parts(draft))]);
   const account=data(x),backup=data(y),d=data(z);
   allowed(account,owner);const meta=metadata(account,backup,owner);this.#checkDraft(d,owner,input.draftId,meta);
   if(d.next!==d.parts||d.count!==d.patchCount||parts.length!==d.parts)fail(409,'record_sync_draft_incomplete');
   const prior=await this.#snapshot(backup,chunks,owner,meta),map=new Map(prior.map(e=>[keyOf(e),e]));
   const docs=new Map(parts.map(p=>[p.id,p.data()])),patch=[];
   for(let i=0;i<d.parts;i++){
    const part=docs.get(partId(i));
    if(!part||part.owner!==owner||part.draftId!==d.id||part.index!==i)fail(503,'record_backup_integrity');
    const entries=await this.#open(part,v=>partAad('draft',owner,meta.revision,meta.epoch,v,i,d.id));
    patch.push(...entries);
   }
   const checked=validateSyncEntries(patch,{bulk:true});checked.bytes.fill(0);
   if(checked.entries.length!==d.patchCount)fail(409,'record_sync_draft_changed');
   // Missing keys are never treated as removals; deletions must be explicit null entries.
   for(const entry of checked.entries)map.set(keyOf(entry),entry);
   if(map.size!==d.targetCount)fail(409,'record_sync_draft_changed');
   const batches=partitionSyncEntries([...map.values()]),revision=meta.revision+1;
   if(!validInt(revision,1))fail(503,'record_backup_integrity');
   const sealed=[];
   for(let i=0;i<batches.length;i++)sealed.push(await this.#seal(batches[i],v=>partAad('backup',owner,revision,meta.epoch,v,i)));
   const row={owner,revision,epoch:meta.epoch,exists:true,count:map.size,updatedAt:this.#clock(),layout:2,pages:batches.length};
   // All reads precede writes. The manifest and all parts become visible in the same transaction.
   for(const chunk of chunks)if(!sealed.some((_,i)=>chunk.id===partId(i)))tx.delete(chunk.ref);
   sealed.forEach((value,index)=>tx.set(this.#chunks(b).doc(partId(index)),{...value,owner,revision,epoch:meta.epoch,index}));
   for(const part of parts)tx.delete(part.ref);tx.delete(draft);tx.set(b,row);
   return metadata(account,row,owner);
  });
 }
 async status(uid){
  const {owner,a,b}=this.#refs(uid);
  return this.#db.runTransaction(async tx=>{const [x,y]=await Promise.all([tx.get(a),tx.get(b)]);return metadata(data(x),data(y),owner)});
 }
 async consent(uid,input){
  if(!exact(input,['version','accepted','expectedRevision'])||input.version!=='v1'||typeof input.accepted!=='boolean'||!validInt(input.expectedRevision,1))
   fail(400,'invalid_record_backup_consent');
  const {owner,a,b}=this.#refs(uid);
  return this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(b)]);const account=data(x),backup=data(y);
   assertOwner(account,owner);
   if(account.revision!==input.expectedRevision)fail(409,'account_revision_conflict');
   if(input.accepted&&!health(account))fail(403,'record_backup_consent_required');
   const draft=this.#draft(owner),parts=input.accepted?[]:await this.#docs(tx,this.#parts(draft));
   const next={...account,recordSyncConsent:input.accepted,revision:account.revision+1};
   if(!validInt(next.revision,1))fail(503,'account_integrity_error');
   if(!input.accepted){for(const part of parts)tx.delete(part.ref);tx.delete(draft)}
   tx.set(a,next);return metadata(next,backup,owner);
  });
 }
 async read(uid){
  const {owner,a,b}=this.#refs(uid);
  const read=()=>this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(b)]);const account=data(x),backup=data(y);
   allowed(account,owner);return {meta:metadata(account,backup,owner),backup};
  });
  const {meta,backup}=await read();
  if(!meta.exists)return {...meta,entries:[]};
  if(backup.layout===2)fail(409,'record_backup_upgrade_required');
  let entries;
  try{
   if(!Buffer.isBuffer(backup.ciphertext)||backup.ciphertext.length<1||backup.ciphertext.length>MAX_SYNC_BYTES||
      !Buffer.isBuffer(backup.nonce)||backup.nonce.length!==12||!Buffer.isBuffer(backup.tag)||backup.tag.length!==16||
      typeof backup.keyVersion!=='string'||!/^[A-Za-z0-9_-]{1,40}$/.test(backup.keyVersion))fail(503,'record_backup_integrity');
   entries=await this.#withKey(backup.keyVersion,key=>{
    const d=createDecipheriv('aes-256-gcm',key,backup.nonce);d.setAAD(aad(owner,meta.revision,meta.epoch,backup.keyVersion));d.setAuthTag(backup.tag);
    const raw=Buffer.concat([d.update(backup.ciphertext),d.final()]);
    try{const result=validateSyncEntries(JSON.parse(raw.toString('utf8')));result.bytes.fill(0);return result.entries}
    finally{raw.fill(0)}
   });
  }catch{fail(503,'record_backup_unavailable')}
  if(entries.length!==meta.count)fail(503,'record_backup_integrity');
  const latest=await this.status(uid);
  if(!latest.consent||latest.accountRevision!==meta.accountRevision||latest.revision!==meta.revision||latest.epoch!==meta.epoch)
   fail(409,'record_backup_changed');
  return {...meta,entries};
 }
 async write(uid,input){
  if(!exact(input,['expectedAccountRevision','expectedRevision','expectedEpoch','entries'])||
    !validInt(input.expectedAccountRevision,1)||!validInt(input.expectedRevision)||!validInt(input.expectedEpoch))
   fail(400,'invalid_record_backup_request');
  const {owner,a,b}=this.#refs(uid),snapshot=validateSyncEntries(input.entries);
  try{
   const next=input.expectedRevision+1;
   if(!validInt(next,1))fail(503,'record_backup_integrity');
   const envelope=await this.#withKey(this.#version,key=>{
    const nonce=randomBytes(12),c=createCipheriv('aes-256-gcm',key,nonce);
    c.setAAD(aad(owner,next,input.expectedEpoch,this.#version));
    const ciphertext=Buffer.concat([c.update(snapshot.bytes),c.final()]);
    return {nonce,ciphertext,tag:c.getAuthTag(),keyVersion:this.#version};
   });
   return await this.#db.runTransaction(async tx=>{
    const [x,y]=await Promise.all([tx.get(a),tx.get(b)]),account=data(x),backup=data(y);
    allowed(account,owner);
    const current=metadata(account,backup,owner);
    if(backup?.layout===2)fail(409,'record_backup_upgrade_required');
    if(current.accountRevision!==input.expectedAccountRevision||current.revision!==input.expectedRevision||current.epoch!==input.expectedEpoch)
     fail(409,'record_backup_changed');
    const row={owner,revision:next,epoch:current.epoch,exists:true,count:snapshot.entries.length,updatedAt:this.#clock(),...envelope};
    tx.set(b,row);return metadata(account,row,owner);
   });
  }finally{snapshot.bytes.fill(0)}
 }
 async erase(uid,input){
  if(!exact(input,['expectedRevision','expectedEpoch'])||!validInt(input.expectedRevision)||!validInt(input.expectedEpoch))fail(400,'invalid_record_backup_delete');
  const {owner,a,b}=this.#refs(uid);
  return this.#db.runTransaction(async tx=>{
   const [x,y]=await Promise.all([tx.get(a),tx.get(b)]),account=data(x),backup=data(y),current=metadata(account,backup,owner);
   if(current.revision!==input.expectedRevision||current.epoch!==input.expectedEpoch)fail(409,'record_backup_changed');
   const draft=this.#draft(owner),[chunks,parts]=await Promise.all([this.#docs(tx,this.#chunks(b)),this.#docs(tx,this.#parts(draft))]);
   for(const chunk of chunks)tx.delete(chunk.ref);for(const part of parts)tx.delete(part.ref);tx.delete(draft);
   if(!current.exists)return current;
   const row={owner,revision:current.revision+1,epoch:current.epoch+1,exists:false,count:0,updatedAt:this.#clock()};
   if(!validInt(row.revision,1)||!validInt(row.epoch,1))fail(503,'record_backup_integrity');
   // Keep only an epoch/revision tombstone; backup ciphertext, nonce and key metadata removed.
   tx.set(b,row);return metadata(account,row,owner);
  });
 }
}
