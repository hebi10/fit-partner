import {createCipheriv,createDecipheriv,randomBytes} from 'node:crypto';
import {exact,fail,ownerKey,validInt} from './runtime-contract.mjs';

export const MAX_SYNC_ENTRIES=256;
export const MAX_SYNC_BYTES=384*1024;
export const SYNC_HTTP_LIMIT=MAX_SYNC_BYTES+8192;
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
export function validateSyncEntries(entries){
 if(!Array.isArray(entries)||entries.length>MAX_SYNC_ENTRIES)fail(413,'record_backup_capacity');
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
 if(bytes.length>MAX_SYNC_BYTES){bytes.fill(0);fail(413,'record_backup_capacity')}
 return {entries:normalized,bytes};
}
function assertOwner(a,owner){
 if(!a||a.ownerKey!==owner||!validInt(a.revision,1))fail(404,'account_not_found');
}
function health(a){return a.active===true&&a.adultConfirmed===true&&a.termsAccepted===true&&a.privacyAccepted===true&&
 a.healthDataAccepted===true&&a.consentVersion==='v1'}
function allowed(a,owner){assertOwner(a,owner);if(!health(a)||a.recordSyncConsent!==true)fail(403,'record_backup_consent_required')}
function data(s){return s.exists?s.data():null}
function metadata(a,b,owner){
 assertOwner(a,owner);
 if(b&&(b.owner!==owner||!validInt(b.revision,1)||!validInt(b.epoch,0)||typeof b.exists!=='boolean'||
    !validInt(b.count,0,MAX_SYNC_ENTRIES)||(!b.exists&&b.count!==0)))fail(503,'record_backup_integrity');
 return {consent:health(a)&&a.recordSyncConsent===true,accountRevision:a.revision,revision:b?.revision??0,
  epoch:b?.epoch??0,exists:b?.exists??false,count:b?.count??0};
}
function aad(owner,revision,epoch,version){return Buffer.from(JSON.stringify(['fp-record-sync-v1',owner,revision,epoch,version]),'utf8')}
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
   const next={...account,recordSyncConsent:input.accepted,revision:account.revision+1};
   if(!validInt(next.revision,1))fail(503,'account_integrity_error');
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
   if(!current.exists)return current;
   const row={owner,revision:current.revision+1,epoch:current.epoch+1,exists:false,count:0,updatedAt:this.#clock()};
   if(!validInt(row.revision,1)||!validInt(row.epoch,1))fail(503,'record_backup_integrity');
   // Keep only an epoch/revision tombstone; backup ciphertext, nonce and key metadata removed.
   tx.set(b,row);return metadata(account,row,owner);
  });
 }
}
