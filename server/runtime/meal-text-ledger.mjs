import {digest,ownerKey,exact,requestKey,validInt,readAccess,validatePricing,validateBillingConfig,estimatedCost,fail} from './runtime-contract.mjs';
import {normalizeMealFood} from './openai-meal-text.mjs';
import {validateMealEstimate} from './openai-meal-photo.mjs';
const row=s=>s.exists?s.data():null;
const month=now=>new Date(now).toISOString().slice(0,7);
const day=now=>new Date(now).toISOString().slice(0,10);
function checked(s,defaults,fields){const r=row(s)??defaults;for(const k of fields)if(!validInt(r[k]))fail(503,'ledger_integrity_error');return r}
function sum(a,b){if(!validInt(a+b))fail(503,'ledger_integrity_error');return a+b}
const fields=['spent','reserved','count'];
function normalize(input){
 if(!exact(input,['foodName','amountGrams','requestKey','foodOnlyConfirmed'])||!requestKey(input.requestKey)||input.foodOnlyConfirmed!==true)
  fail(400,'food_confirmation_required');
 return normalizeMealFood({foodName:input.foodName,amountGrams:input.amountGrams});
}
function estimateResult(e){
 if(!e)return null;
 if(e.status==='insufficient')return exact(e,['status','estimated','requiresManualEntry'])&&e.estimated===true&&e.requiresManualEntry===true?e:null;
 const {estimated,requiresUserConfirmation,...raw}=e;
 if(estimated!==true||requiresUserConfirmation!==true)return null;
 return validateMealEstimate(raw);
}
/** One shared owner lock and monetary budget with report, plan and meal photo.
 * Only digest and result range are persisted, not original food name or provider text.
 */
export class RuntimeMealTextLedger{
 #db;#price;#billing;#clock;
 constructor(db,{pricing,billing,clock=()=>Date.now()}={}){
  if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw Error('Firestore required');
  this.#db=db;this.#price=validatePricing(pricing);this.#billing=validateBillingConfig(billing);this.#clock=clock;
 }
 #ref(p){return this.#db.doc(p)}
 #account(o){return this.#ref('runtimeAccounts/'+o)}
 #request(id){return this.#ref('runtimeAiRequests/'+id)}
 #owner(o){return this.#ref('runtimeAiOwners/'+o)}
 #usage(o,w){return this.#ref('runtimeAiUsage/'+digest([o,w]))}
 #daily(o,d){return this.#ref('runtimeAiMealTextDays/'+digest([o,d]))}
 #global(){return this.#ref('runtimeAiControl/global')}
 #monthly(now){return this.#ref('runtimeAiMonths/'+month(now))}
 #read(r,o){if(!r||r.owner!==o||r.operation!=='meal-text')fail(404,'reservation_not_found');return r}
 async reserve(uid,input){
  const food=normalize(input),owner=ownerKey(uid),id=digest([owner,input.requestKey]),requestRef=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),[a,p]=await Promise.all([tx.get(this.#account(owner)),tx.get(requestRef)]),account=row(a),prior=row(p);
   const access=readAccess(account,owner,now,this.#billing);
   const fingerprint=digest(['meal-text-v1',owner,input.requestKey,food,account.revision]);
   if(prior){
    if(prior.owner!==owner||prior.operation!=='meal-text'||prior.fingerprint!==fingerprint)fail(409,'idempotency_conflict');
    return {id,status:prior.status,replay:true,...(prior.status==='settled'?{estimate:prior.estimate??null}:{})};
   }
   const d=day(now),oRef=this.#owner(owner),uRef=this.#usage(owner,access.window),dRef=this.#daily(owner,d),gRef=this.#global(),mRef=this.#monthly(now);
   const [o,u,dy,g,m]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(dRef),tx.get(gRef),tx.get(mRef)]);
   const usage=checked(u,{spent:0,reserved:0,count:0},fields),daily=checked(dy,{count:0},['count']);
   const global=checked(g,{outstanding:0,halted:false},['outstanding']),monthly=checked(m,{spent:0},['spent']);
   const limit=access.tier==='trial'?10:60,count=usage.mealTextCount??0;
   if(!validInt(count,0,60))fail(503,'ledger_integrity_error');
   if((row(o)??{active:null}).active!==null)fail(409,'request_in_flight');
   if(global.halted!==false)fail(503,'budget_reconciliation_required');
   const reserved=estimatedCost(this.#price,this.#price.inputCeiling,this.#price.outputLimit);
   if(count>=limit||daily.count>=(access.tier==='trial'?2:3)||sum(sum(usage.spent,usage.reserved),reserved)>access.budget||
      sum(sum(monthly.spent,global.outstanding),reserved)>this.#price.globalMonthlyBudgetMilliKrw)fail(429,'budget_or_quota_limit');
   tx.set(requestRef,{operation:'meal-text',owner,fingerprint,accountRevision:account.revision,window:access.window,tier:access.tier,
    day:d,pricing:this.#price,reserved,status:'reserved',createdAt:now});
   tx.set(oRef,{active:id});tx.set(uRef,{...usage,reserved:sum(usage.reserved,reserved),mealTextCount:count+1});
   tx.set(dRef,{count:daily.count+1});tx.set(gRef,{...global,outstanding:sum(global.outstanding,reserved)});
   return {id,status:'reserved',replay:false,pricing:this.#price,food};
  });
 }
 async checkForSend(uid,id){
  const owner=ownerKey(uid);
  await this.#db.runTransaction(async tx=>{
   const [r,a,o,g]=await Promise.all([tx.get(this.#request(id)),tx.get(this.#account(owner)),tx.get(this.#owner(owner)),tx.get(this.#global())]);
   const record=this.#read(row(r),owner),account=row(a),access=readAccess(account,owner,this.#clock(),this.#billing);
   if(record.status!=='reserved'||row(o)?.active!==id||row(g)?.halted!==false||account.revision!==record.accountRevision||
     access.window!==record.window||access.tier!==record.tier)fail(409,'meal_context_changed');
  });
 }
 async releaseUnsent(uid,id){
  const owner=ownerKey(uid),ref=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const r=this.#read(row(await tx.get(ref)),owner);
   if(r.status==='released')return {status:'released'};
   if(r.status!=='reserved'||!validInt(r.reserved,1))fail(409,'reservation_not_available');
   const oRef=this.#owner(owner),uRef=this.#usage(owner,r.window),dRef=this.#daily(owner,r.day),gRef=this.#global();
   const [o,u,d,g]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(dRef),tx.get(gRef)]);
   const usage=checked(u,{},fields),daily=checked(d,{},['count']),global=checked(g,{},['outstanding']);
   if(row(o)?.active!==id||!validInt(usage.mealTextCount,1,60)||daily.count<1||usage.reserved<r.reserved||global.outstanding<r.reserved)fail(503,'ledger_integrity_error');
   tx.set(ref,{...r,status:'released',releasedAt:this.#clock()});
   tx.set(oRef,{active:null});tx.set(uRef,{...usage,reserved:usage.reserved-r.reserved,mealTextCount:usage.mealTextCount-1});
   tx.set(dRef,{count:daily.count-1});tx.set(gRef,{...global,outstanding:global.outstanding-r.reserved});
   return {status:'released'};
  });
 }
 async unknown(uid,id){
  const owner=ownerKey(uid),ref=this.#request(id);
  await this.#db.runTransaction(async tx=>{
   const r=this.#read(row(await tx.get(ref)),owner);
   if(r.status==='reserved')tx.set(ref,{...r,status:'unknown'});
  });
 }
 async settle(uid,id,result){
  const owner=ownerKey(uid),ref=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),r=this.#read(row(await tx.get(ref)),owner);
   if(!['reserved','unknown'].includes(r.status))return {status:r.status,replay:true};
   const price=validatePricing(r.pricing),actual=estimatedCost(price,result?.usage?.inputTokens,result?.usage?.outputTokens);
   if(!validInt(r.reserved,1))fail(503,'ledger_integrity_error');
   const oRef=this.#owner(owner),uRef=this.#usage(owner,r.window),gRef=this.#global(),mRef=this.#monthly(now);
   const [o,u,g,m,a]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(gRef),tx.get(mRef),tx.get(this.#account(owner))]);
   const usage=checked(u,{},fields),global=checked(g,{},['outstanding']),monthly=checked(m,{spent:0},['spent']);
   if(row(o)?.active!==id||usage.reserved<r.reserved||global.outstanding<r.reserved)fail(503,'ledger_integrity_error');
   const over=actual>r.reserved||result.usage.inputTokens>price.inputCeiling||result.usage.outputTokens>price.outputLimit;
   let estimate=null;
   try{
    const account=row(a),access=readAccess(account,owner,now,this.#billing);
    if(!over&&global.halted===false&&account.revision===r.accountRevision&&access.window===r.window&&access.tier===r.tier)estimate=estimateResult(result.estimate);
   }catch{}
   tx.set(ref,{...r,status:'settled',settledAt:now,estimatedMilliKrw:actual,estimate});
   tx.set(oRef,{active:null});tx.set(uRef,{...usage,reserved:usage.reserved-r.reserved,spent:sum(usage.spent,actual)});
   tx.set(mRef,{spent:sum(monthly.spent,actual)});tx.set(gRef,{outstanding:global.outstanding-r.reserved,halted:global.halted!==false||over});
   return {status:'settled',estimate,replay:false};
  });
 }
}
export function createMealTextHandler({verifyIdentity,ledger,provider}){
 return async request=>{
  if(request?.method!=='POST'||request.path!=='/v1/ai/meal-text')fail(404,'unknown_ai_route');
  const uid=await verifyIdentity(request.headers),reserved=await ledger.reserve(uid,request.body);
  if(reserved.replay){const {id,...safe}=reserved;return safe}
  try{await ledger.checkForSend(uid,reserved.id)}catch(e){await ledger.releaseUnsent(uid,reserved.id);throw e}
  let result;
  try{result=await provider(reserved.food,reserved.pricing)}catch{await ledger.unknown(uid,reserved.id);fail(503,'provider_result_unknown')}
  return ledger.settle(uid,reserved.id,result);
 };
}
