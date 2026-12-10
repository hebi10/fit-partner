import {digest,ownerKey,exact,requestKey,validInt,readAccess,validatePricing,validateBillingConfig,estimatedCost,fail} from './runtime-contract.mjs';
import {photoId,photoRef,accountRef,assertPhotoAccount,assertReadyPhoto} from './private-media.mjs';
import {imageHash} from './private-image.mjs';
import {validateMealEstimate} from './openai-meal-photo.mjs';
const row=s=>s.exists?s.data():null;
const month=now=>new Date(now).toISOString().slice(0,7);
function checked(s,defaults,fields){const r=row(s)??defaults;for(const k of fields)if(!validInt(r[k]))fail(503,'ledger_integrity_error');return r}
function sum(a,b){if(!validInt(a+b))fail(503,'ledger_integrity_error');return a+b}
const fields=['spent','reserved','count'];
/** Shares global/user monetary budgets, request keys and in-flight owner lock with report ledger.
 * No photo requests during trial. 20 per UTC month is a provisional limit, not a published entitlement.
 */
export class RuntimeMealPhotoLedger{
 #db;#pricing;#billing;#clock;
 constructor(db,{pricing,billing,clock=()=>Date.now()}){
  if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw Error('Firestore required');
  this.#db=db;this.#pricing=validatePricing(pricing);this.#billing=validateBillingConfig(billing);this.#clock=clock;
 }
 #ref(p){return this.#db.doc(p)}
 #owner(o){return this.#ref('runtimeAiOwners/'+o)}
 #request(id){return this.#ref('runtimeAiRequests/'+id)}
 #usage(o,w){return this.#ref('runtimeAiUsage/'+digest([o,w]))}
 #control(){return this.#ref('runtimeAiControl/global')}
 #monthly(now){return this.#ref('runtimeAiMonths/'+month(now))}
 #authorize(account,photo,owner,id,now){
  const access=readAccess(account,owner,now,this.#billing);
  if(access.tier!=='paid')fail(403,'meal_photo_paid_only');
  assertPhotoAccount(account,owner,{read:true});assertReadyPhoto(photo,owner,id);
  if(photo.purpose!=='meal')fail(403,'meal_photo_only');
  return access;
 }
 async reserve(uid,input){
  if(!exact(input,['photoId','photoRevision','requestKey','aiConsentVersion','foodOnlyConfirmed'])||!photoId(input.photoId)||!validInt(input.photoRevision,1)||
    !requestKey(input.requestKey)||input.aiConsentVersion!=='v1'||input.foodOnlyConfirmed!==true)fail(400,'meal_photo_consent_required');
  const owner=ownerKey(uid),id=digest([owner,input.requestKey]),aRef=accountRef(this.#db,owner),pRef=photoRef(this.#db,input.photoId),rRef=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),[a,p,r]=await Promise.all([tx.get(aRef),tx.get(pRef),tx.get(rRef)]),account=row(a),photo=row(p),prior=row(r);
   const access=this.#authorize(account,photo,owner,input.photoId,now);
   if(photo.revision!==input.photoRevision)fail(409,'photo_changed');
   const fingerprint=digest(['meal-photo',photo.id,photo.revision,photo.generation,account.revision,'v1']);
   if(prior){if(prior.owner!==owner||prior.operation!=='meal-photo'||prior.fingerprint!==fingerprint)fail(409,'idempotency_conflict');
    return {id,status:prior.status,replay:true,...(prior.status==='settled'?{estimate:prior.estimate??null}:{})};}
   const oRef=this.#owner(owner),uRef=this.#usage(owner,access.window),gRef=this.#control(),mRef=this.#monthly(now),periodRef=this.#ref('runtimeAiPhotoPeriods/'+digest([owner,access.window,photo.id]));
   const [o,u,g,m,duplicate]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(gRef),tx.get(mRef),tx.get(periodRef)]);
   const lock=row(o)??{active:null},usage=checked(u,{spent:0,reserved:0,count:0,photoCount:0},fields),global=checked(g,{outstanding:0,halted:false},['outstanding']),monthly=checked(m,{spent:0},['spent']);
   const photoCount=usage.photoCount??0;if(!validInt(photoCount,0,20))fail(503,'ledger_integrity_error');
   if(lock.active!==null)fail(409,'request_in_flight');
   if(duplicate.exists)fail(409,'photo_already_analyzed');
   if(global.halted!==false)fail(503,'budget_reconciliation_required');
   const reserved=estimatedCost(this.#pricing,this.#pricing.inputCeiling,this.#pricing.outputLimit);
   if(photoCount>=20||sum(sum(usage.spent,usage.reserved),reserved)>access.budget||sum(sum(monthly.spent,global.outstanding),reserved)>this.#pricing.globalMonthlyBudgetMilliKrw)fail(429,'budget_or_quota_limit');
   const record={operation:'meal-photo',owner,photoId:photo.id,photoRevision:photo.revision,photoGeneration:photo.generation,accountRevision:account.revision,
     window:access.window,fingerprint,pricing:this.#pricing,reserved,status:'reserved',createdAt:now};
   tx.set(rRef,record);tx.set(oRef,{active:id});tx.set(uRef,{...usage,reserved:sum(usage.reserved,reserved),photoCount:photoCount+1});
   tx.set(periodRef,{requestId:id});tx.set(gRef,{...global,outstanding:sum(global.outstanding,reserved)});
   return {id,status:'reserved',replay:false,pricing:this.#pricing};
  });
 }
 async imageForSend(uid,id,objects){
  const owner=ownerKey(uid),rRef=this.#request(id);
  const load=()=>this.#db.runTransaction(async tx=>{
   const r=row(await tx.get(rRef));
   if(!r||r.owner!==owner||r.operation!=='meal-photo'||r.status!=='reserved')fail(409,'reservation_not_available');
   const [a,p]=await Promise.all([tx.get(accountRef(this.#db,owner)),tx.get(photoRef(this.#db,r.photoId))]);const account=row(a),photo=row(p);
   this.#authorize(account,photo,owner,r.photoId,this.#clock());
   if(account.revision!==r.accountRevision||photo.revision!==r.photoRevision||photo.generation!==r.photoGeneration)fail(409,'photo_changed');
   return photo;
  });
  const p=await load(),bytes=await objects.get(p.objectName,p.generation,p.bytes);
  if(!Buffer.isBuffer(bytes)||bytes.length!==p.bytes||imageHash(bytes)!==p.sha256)fail(503,'photo_integrity_error');
  // Recheck consent and generation immediately before provider dispatch.
  await load();return bytes;
 }
 /** Only the handler's pre-provider failure path may release a proven unsent reservation.
  * Never release unknown usage or accept a client assertion about provider dispatch.
  */
 async releaseUnsent(uid,id){
  const owner=ownerKey(uid),ref=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const r=row(await tx.get(ref));
   if(!r||r.owner!==owner||r.operation!=='meal-photo')fail(404,'reservation_not_found');
   if(r.status==='released')return {status:'released'};
   if(r.status!=='reserved')fail(409,'reservation_not_available');
   if(!validInt(r.reserved,1))fail(503,'ledger_integrity_error');
   const oRef=this.#owner(owner),uRef=this.#usage(owner,r.window),gRef=this.#control(),periodRef=this.#ref('runtimeAiPhotoPeriods/'+digest([owner,r.window,r.photoId]));
   const [o,u,g,p]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(gRef),tx.get(periodRef)]);
   const usage=checked(u,{},fields),global=checked(g,{},['outstanding']);
   if(row(o)?.active!==id||row(p)?.requestId!==id||!validInt(usage.photoCount,1,20)||usage.reserved<r.reserved||global.outstanding<r.reserved)fail(503,'ledger_integrity_error');
   tx.set(ref,{...r,status:'released',releasedAt:this.#clock(),reason:'not_sent'});
   tx.set(oRef,{active:null});
   tx.set(uRef,{...usage,reserved:usage.reserved-r.reserved,photoCount:usage.photoCount-1});
   tx.set(gRef,{...global,outstanding:global.outstanding-r.reserved});
   tx.delete(periodRef);
   return {status:'released'};
  });
 }
 async unknown(uid,id){
  const owner=ownerKey(uid),ref=this.#request(id);
  await this.#db.runTransaction(async tx=>{const r=row(await tx.get(ref));if(!r||r.owner!==owner||r.operation!=='meal-photo')fail(404,'reservation_not_found');if(r.status==='reserved')tx.set(ref,{...r,status:'unknown'})});
 }
 async settle(uid,id,result){
  const owner=ownerKey(uid),rRef=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),r=row(await tx.get(rRef));if(!r||r.owner!==owner||r.operation!=='meal-photo')fail(404,'reservation_not_found');
   if(!['reserved','unknown'].includes(r.status))return {status:r.status,replay:true};
   const price=validatePricing(r.pricing),actual=estimatedCost(price,result?.usage?.inputTokens,result?.usage?.outputTokens);
   if(!validInt(r.reserved,1))fail(503,'ledger_integrity_error');
   const oRef=this.#owner(owner),uRef=this.#usage(owner,r.window),gRef=this.#control(),mRef=this.#monthly(now);
   const [o,u,g,m,a,p]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(gRef),tx.get(mRef),tx.get(accountRef(this.#db,owner)),tx.get(photoRef(this.#db,r.photoId))]);
   const usage=checked(u,{},fields),global=checked(g,{},['outstanding']),monthly=checked(m,{spent:0},['spent']);
   if(row(o)?.active!==id||usage.reserved<r.reserved||global.outstanding<r.reserved)fail(503,'ledger_integrity_error');
   const over=actual>r.reserved||result.usage.inputTokens>price.inputCeiling||result.usage.outputTokens>price.outputLimit;let estimate=null;
   try{const account=row(a),photo=row(p);this.#authorize(account,photo,owner,r.photoId,now);
    if(!over&&account.revision===r.accountRevision&&photo.revision===r.photoRevision&&photo.generation===r.photoGeneration){
     // Provider returns only validated schema. Strip server-added display flags, then validate once more.
     const e=result.estimate;
     if(e){const {estimated,requiresUserConfirmation,requiresManualEntry,...raw}=e;
      estimate=e.status==='insufficient'&&e.requiresManualEntry===true?{status:'insufficient',estimated:true,requiresManualEntry:true}:validateMealEstimate(raw);}
    }
   }catch{}
   tx.set(rRef,{...r,status:'settled',settledAt:now,estimatedMilliKrw:actual,estimate});tx.set(oRef,{active:null});
   tx.set(uRef,{...usage,reserved:usage.reserved-r.reserved,spent:sum(usage.spent,actual)});
   tx.set(mRef,{spent:sum(monthly.spent,actual)});tx.set(gRef,{outstanding:global.outstanding-r.reserved,halted:global.halted!==false||over});
   return {status:'settled',estimate,replay:false};
  });
 }
}
export function createMealPhotoHandler({verifyIdentity,ledger,objects,provider}){
 return async request=>{
  if(request?.method!=='POST'||request.path!=='/v1/ai/meal-photo')fail(404,'unknown_ai_route');
  const uid=await verifyIdentity(request.headers),r=await ledger.reserve(uid,request.body);
  if(r.replay)return {status:r.status,replay:true,...(r.estimate?{estimate:r.estimate}:{})};
  let image;
  try{image=await ledger.imageForSend(uid,r.id,objects)}
  catch(e){await ledger.releaseUnsent(uid,r.id);throw e;}
  let result;
  try{result=await provider(image,r.pricing)}
  catch{await ledger.unknown(uid,r.id);fail(503,'provider_result_unknown')}
  return ledger.settle(uid,r.id,result);
 };
}
