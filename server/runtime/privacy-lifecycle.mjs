import {ownerKey, exact, requestKey, validInt, fail} from './runtime-contract.mjs';
import {BULK_SYNC_PARTS} from './record-sync.mjs';

const row=s=>s.exists?s.data():null;
const ownerPattern=/^[a-f0-9]{64}$/;
const validTime=n=>validInt(n,1,Number.MAX_SAFE_INTEGER);
function verifyIntake(r,owner){
 if(r.owner!==owner||!requestKey(r.requestId)||!validInt(r.accountRevision,1)||!validTime(r.preparedAt)||
    !['prepared','cancelled','processing','records_removed'].includes(r.state)||
    (r.state==='cancelled'&&!validTime(r.cancelledAt))||
    (r.state!=='cancelled'&&r.cancelledAt!==undefined)||
    (r.state==='records_removed'&&!validTime(r.recordDataRemovedAt)))fail(503,'deletion_integrity_error');
}

/** Internal maintenance entry point. No HTTP route, no scheduler or credentials installed.
 * One bounded page per call. Expiration is rechecked in the transaction; a concurrently
 * replaced draft/part cannot be removed. Never touches a committed backup or its parts.
 */
export async function cleanupExpiredRecordDrafts(db,{clock=()=>Date.now(),limit=20}={}){
 const cutoff=clock();
 if(!validTime(cutoff)||!validInt(limit,1,50))fail(400,'invalid_cleanup_bounds');
 const candidates=await db.collection('runtimeRecordSyncDrafts').where('expiresAt','<=',cutoff).limit(limit).get();
 const result={scanned:candidates.size,removed:0,skipped:0,invalid:0};
 for(const candidate of candidates.docs){
  const expected=candidate.data(),owner=candidate.id;
  if(!ownerPattern.test(owner)||expected.owner!==owner||!requestKey(expected.id)||!validTime(expected.expiresAt)){
   result.invalid++;continue;
  }
  const outcome=await db.runTransaction(async tx=>{
   const current=row(await tx.get(candidate.ref));
   if(!current||current.id!==expected.id||current.expiresAt!==expected.expiresAt)return 'skipped';
   if(current.owner!==owner||!validTime(current.expiresAt)||current.expiresAt>cutoff||
     !validInt(current.next,0,BULK_SYNC_PARTS))return 'invalid';
   const parts=await tx.get(candidate.ref.collection('runtimeSyncDraftParts').limit(BULK_SYNC_PARTS+1));
   const indices=new Set();
   for(const part of parts.docs){
    const p=part.data();
    if(p.owner!==owner||p.draftId!==current.id||!validInt(p.index,0,BULK_SYNC_PARTS-1)||
       part.id!=='part-'+String(p.index).padStart(2,'0')||indices.has(p.index)||p.index>=current.next)return 'invalid';
    indices.add(p.index);
   }
   if(parts.size!==current.next)return 'invalid';
   for(const part of parts.docs)tx.delete(part.ref);
   tx.delete(candidate.ref);
   return 'removed';
  });
  result[outcome]++;
 }
 return result;
}

/** Deletion intake domain, intentionally NOT mounted as an HTTP endpoint.
 * Caller must supply the verified current UID from the recent-auth verifier, never from JSON.
 * An intake is not deletion, does not lock/sign out an account, and must not be shown as a
 * completed or operational request until a durable worker + Auth revocation are integrated.
 */
export class RuntimeDeletionIntake{
 #db;#clock;
 constructor(db,{clock=()=>Date.now()}={}){this.#db=db;this.#clock=clock}
 async prepare(uid,input){
  if(!exact(input,['requestId','expectedAccountRevision','confirmation','subscriptionAcknowledged'])||
     !requestKey(input.requestId)||!validInt(input.expectedAccountRevision,1)||
     input.confirmation!=='delete-account'||input.subscriptionAcknowledged!==true)
   fail(400,'invalid_deletion_request');
  const owner=ownerKey(uid),aRef=this.#db.doc('runtimeAccounts/'+owner),ref=this.#db.doc('runtimeDeletionIntakes/'+owner);
  return this.#db.runTransaction(async tx=>{
   const [a,r]=await Promise.all([tx.get(aRef),tx.get(ref)]),account=row(a),prior=row(r);
   if(!account||account.ownerKey!==owner||account.active!==true||!validInt(account.revision,1))fail(403,'account_required');
   if(account.revision!==input.expectedAccountRevision)fail(409,'account_revision_conflict');
   if(prior)verifyIntake(prior,owner);
   if(prior?.state==='cancelled'&&prior.requestId===input.requestId)fail(409,'deletion_request_cancelled');
   if(prior&&prior.state!=='cancelled'){
    if(prior.state!=='prepared'||prior.requestId!==input.requestId||prior.accountRevision!==input.expectedAccountRevision)
     fail(409,'deletion_request_conflict');
    return {state:'prepared',requestId:prior.requestId,preparedAt:prior.preparedAt,deleted:false};
   }
   const preparedAt=this.#clock();if(!validTime(preparedAt))fail(503,'invalid_clock');
   const prepared={owner,requestId:input.requestId,accountRevision:account.revision,state:'prepared',preparedAt};
   tx.set(ref,prepared);
   return {state:'prepared',requestId:prepared.requestId,preparedAt,deleted:false};
  });
 }
 /** Only an unfenced preparation may be cancelled. Never unlock or restore a processing account. */
 async cancel(uid,input){
  if(!exact(input,['requestId'])||!requestKey(input.requestId))fail(400,'invalid_deletion_request');
  const owner=ownerKey(uid),aRef=this.#db.doc('runtimeAccounts/'+owner),ref=this.#db.doc('runtimeDeletionIntakes/'+owner);
  return this.#db.runTransaction(async tx=>{
   const [a,r]=await Promise.all([tx.get(aRef),tx.get(ref)]),account=row(a),prior=row(r);
   if(!account||account.ownerKey!==owner||account.active!==true||account.deletionRequestId||
      !prior||prior.requestId!==input.requestId)fail(409,'deletion_not_cancellable');
   verifyIntake(prior,owner);
   if(prior.state==='cancelled')return {state:'cancelled',requestId:prior.requestId,deleted:false};
   if(prior.state!=='prepared')fail(409,'deletion_not_cancellable');
   const cancelledAt=this.#clock();if(!validTime(cancelledAt))fail(503,'invalid_clock');
   tx.set(ref,{...prior,state:'cancelled',cancelledAt});
   return {state:'cancelled',requestId:prior.requestId,deleted:false};
  });
 }
 async get(uid){
  const owner=ownerKey(uid),ref=this.#db.doc('runtimeDeletionIntakes/'+owner);
  const r=row(await ref.get());
  if(!r)return {state:'none',deleted:false};
  verifyIntake(r,owner);
  return {state:r.state,requestId:r.requestId,preparedAt:r.preparedAt,deleted:false};
 }
}

/** Internal worker phase, not an API. A future orchestrator must first atomically fence
 * the account, drain prior operations, and transition the matching intake to processing.
 * This phase deletes only the verified owner's profile and server record data. It does
 * not touch billing, Auth, photos, AI, community or records on other devices.
 */
export async function removeLockedAccountRecordData(db,{uid,requestId,clock=()=>Date.now()}={}){
 if(!requestKey(requestId))fail(400,'invalid_deletion_request');
 const owner=ownerKey(uid),a=db.doc('runtimeAccounts/'+owner),job=db.doc('runtimeDeletionIntakes/'+owner),
  profile=db.doc('runtimeProfiles/'+owner),backup=db.doc('runtimeRecordBackups/'+owner),draft=db.doc('runtimeRecordSyncDrafts/'+owner);
 return db.runTransaction(async tx=>{
  const [aSnap,jSnap,pSnap,bSnap,dSnap,backupParts,draftParts]=await Promise.all([
   tx.get(a),tx.get(job),tx.get(profile),tx.get(backup),tx.get(draft),
   tx.get(backup.collection('runtimeSyncBackupParts').limit(BULK_SYNC_PARTS+1)),
   tx.get(draft.collection('runtimeSyncDraftParts').limit(BULK_SYNC_PARTS+1))
  ]);
  const account=row(aSnap),j=row(jSnap),p=row(pSnap),b=row(bSnap),d=row(dSnap);
  if(!account||account.ownerKey!==owner||account.active!==false||account.deletionRequestId!==requestId||
     !j||j.owner!==owner||j.requestId!==requestId||!['processing','records_removed'].includes(j.state))
   fail(409,'deletion_not_fenced');
  verifyIntake(j,owner);
  if((p&&p.ownerKey!==owner)||(b&&b.owner!==owner)||(d&&d.owner!==owner))fail(503,'deletion_integrity_error');
  for(const parts of [backupParts,draftParts]){
   if(parts.size>BULK_SYNC_PARTS)fail(503,'deletion_integrity_error');
   for(const part of parts.docs){
    const item=part.data();
    if(item.owner!==owner||!validInt(item.index,0,BULK_SYNC_PARTS-1)||
       part.id!=='part-'+String(item.index).padStart(2,'0'))fail(503,'deletion_integrity_error');
   }
  }
  if(j.state==='records_removed'&&(p||b||d||backupParts.size||draftParts.size))
   fail(503,'deletion_data_reappeared');
  if(j.state==='records_removed')return {state:j.state,deleted:false};
  const at=clock();if(!validTime(at))fail(503,'invalid_clock');
  for(const parts of [backupParts,draftParts])for(const part of parts.docs)tx.delete(part.ref);
  tx.delete(profile);tx.delete(backup);tx.delete(draft);
  tx.set(job,{...j,state:'records_removed',recordDataRemovedAt:at});
  return {state:'records_removed',deleted:false};
 });
}
