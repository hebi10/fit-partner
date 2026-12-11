import {TRIAL_MS} from '../core/policy.mjs';
import {validateProfile} from '../core/profile-contract.mjs';
import {accountConsent,digest,ownerKey,validInt,requestKey,exact,readAccess,validatePricing,validateBillingConfig,estimatedCost,fail} from './runtime-contract.mjs';
import {prepareRuntimePlan,buildSelectedPlan} from './plan-selection.mjs';
const row=s=>s.exists?s.data():null;
const month=now=>new Date(now).toISOString().slice(0,7);
const utcDay=now=>new Date(now).toISOString().slice(0,10);
const sum=(a,b)=>{if(!validInt(a+b))fail(503,'ledger_integrity_error');return a+b};
function checked(s,defaults,fields){const r=row(s)??defaults;for(const k of fields)if(!validInt(r[k]))fail(503,'ledger_integrity_error');return r}
const fields=['spent','reserved','count'];
function localDay(now,zone){
 const p=Object.fromEntries(new Intl.DateTimeFormat('en-CA',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date(now)).map(x=>[x.type,x.value]));
 return p.year+'-'+p.month+'-'+p.day;
}
function normalize(input){
 if(!exact(input,['requestKey','expectedProfileRevision','startDate','visitOffsets','activeSymptoms','trialConsent'])||
   !requestKey(input.requestKey)||!validInt(input.expectedProfileRevision,1)||typeof input.startDate!=='string'||
   !/^\d{4}-\d{2}-\d{2}$/.test(input.startDate)||!Array.isArray(input.visitOffsets)||![3,4].includes(input.visitOffsets.length)||
   input.visitOffsets.some(x=>!Number.isInteger(x)||x<0||x>6)||new Set(input.visitOffsets).size!==input.visitOffsets.length||
   typeof input.trialConsent!=='boolean')fail(400,'invalid_plan_request');
 if(input.activeSymptoms!==false)fail(409,'safety_check_required');
 return {...input,visitOffsets:[...input.visitOffsets].sort((a,b)=>a-b)};
}
function accessFor(account,owner,input,now,billing){
 accountConsent(account,owner);
 if(input.trialConsent===true){
  if(account.everPurchased!==false||account.paid!=null||account.trial!=null||account.billingInvalidated===true)fail(403,'trial_ineligible');
  return {tier:'trial',window:'trial',budget:500_000,starter:true};
 }
 return {...readAccess(account,owner,now,billing),starter:false};
}
function accessMatches(access,r){return access.window===r.window&&access.starter===r.starter&&access.tier===r.tier}
function lockRow(s){return row(s)??{active:null}}
function checkedCount(value,max){if(!validInt(value,0,max))fail(503,'ledger_integrity_error');return value}

/** Durable, owner-scoped plan reservation, shared with report and meal budgets/locks.
 * Provider I/O is outside Firestore transactions; unknown usage stays reserved.
 * prepare is an internal dependency for synthetic tests; runtime uses canonical catalog only.
 */
export class RuntimePlanLedger{
 #db;#pricing;#billing;#clock;#prepare;
 constructor(db,{pricing,billing,clock=()=>Date.now(),prepare=prepareRuntimePlan}={}){
  if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function'||typeof prepare!=='function')throw Error('Firestore and plan preparation required');
  this.#db=db;this.#pricing=validatePricing(pricing);this.#billing=validateBillingConfig(billing);this.#clock=clock;this.#prepare=prepare;
 }
 #ref(path){return this.#db.doc(path)}
 #account(owner){return this.#ref('runtimeAccounts/'+owner)}
 #profile(owner){return this.#ref('runtimeProfiles/'+owner)}
 #request(id){return this.#ref('runtimeAiRequests/'+id)}
 #lock(owner){return this.#ref('runtimeAiOwners/'+owner)}
 #usage(owner,window){return this.#ref('runtimeAiUsage/'+digest([owner,window]))}
 #day(owner,day){return this.#ref('runtimeAiPlanDays/'+digest([owner,day]))}
 #control(){return this.#ref('runtimeAiControl/global')}
 #month(now){return this.#ref('runtimeAiMonths/'+month(now))}
 #plan(owner,id){return this.#ref('runtimePlans/'+digest([owner,id]))}
 #active(owner){return this.#ref('runtimeActivePlans/'+owner)}
 #now(){const now=this.#clock();if(!validInt(now,0,Number.MAX_SAFE_INTEGER-TRIAL_MS))fail(503,'invalid_clock');return now}
 #context(account,p,owner,input,now,requireToday=true){
  accountConsent(account,owner);
  if(!p||p.ownerKey!==owner||p.revision!==input.expectedProfileRevision)fail(409,'profile_revision_conflict');
  const profile=validateProfile(p.profile);
  if(requireToday&&input.startDate!==localDay(now,profile.timezone))fail(409,'plan_start_date_changed');
  const prepared=this.#prepare({profile,startDate:input.startDate,visitOffsets:input.visitOffsets,activeSymptoms:false});
  if(typeof prepared?.catalogDigest!=='string'||!/^[a-f0-9]{64}$/.test(prepared.catalogDigest))fail(503,'catalog_integrity_error');
  const fingerprint=digest(['plan',input.expectedProfileRevision,input.startDate,input.visitOffsets,input.trialConsent,prepared.catalogDigest,prepared.input]);
  return {prepared,fingerprint};
 }
 #checkRequest(r,owner){if(!r||r.owner!==owner||r.operation!=='plan')fail(404,'reservation_not_found');return r}
 #result(r,p,replay){
  if(!p||p.ownerKey!==r.owner||p.planId!==r.planId||p.profileRevision!==r.input.expectedProfileRevision||p.catalogDigest!==r.catalogDigest)fail(503,'plan_integrity_error');
  return {status:'settled',replay,plan:p.plan,catalogVersion:p.catalogVersion,trialActivated:r.trialActivated===true,trialExpiresAt:r.trialExpiresAt??null};
 }
 async reserve(uid,raw){
  const input=normalize(raw),owner=ownerKey(uid),id=digest([owner,input.requestKey]),aRef=this.#account(owner),pRef=this.#profile(owner),rRef=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const now=this.#now(),[a,p,prior]=await Promise.all([tx.get(aRef),tx.get(pRef),tx.get(rRef)]),account=row(a),profile=row(p),old=row(prior);
   const {prepared,fingerprint}=this.#context(account,profile,owner,input,now,!old);
   if(old){
    if(old.owner!==owner||old.operation!=='plan'||old.fingerprint!==fingerprint)fail(409,'idempotency_conflict');
    if(old.status==='settled'&&old.planId)return this.#result(old,row(await tx.get(this.#plan(owner,old.planId))),true);
    return {id,status:old.status,replay:true};
   }
   const access=accessFor(account,owner,input,now,this.#billing),day=utcDay(now);
   const oRef=this.#lock(owner),uRef=this.#usage(owner,access.window),dRef=this.#day(owner,day),gRef=this.#control(),mRef=this.#month(now);
   const [o,u,d,g,m]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(dRef),tx.get(gRef),tx.get(mRef)]);
   const usage=checked(u,{spent:0,reserved:0,count:0},fields),daily=checked(d,{count:0},['count']);
   const global=checked(g,{outstanding:0,halted:false},['outstanding']),monthly=checked(m,{spent:0},['spent']);
   const limit=access.tier==='trial'?2:8,planCount=checkedCount(usage.planCount??0,limit);
   if(lockRow(o).active!==null)fail(409,'request_in_flight');
   if(global.halted!==false)fail(503,'budget_reconciliation_required');
   const reserved=estimatedCost(this.#pricing,this.#pricing.inputCeiling,this.#pricing.outputLimit);
   if(planCount>=limit||daily.count>=2||sum(sum(usage.spent,usage.reserved),reserved)>access.budget||
      sum(sum(monthly.spent,global.outstanding),reserved)>this.#pricing.globalMonthlyBudgetMilliKrw)fail(429,'budget_or_quota_limit');
   // No trial is granted until a validated plan and cost settlement commit together.
   tx.set(rRef,{owner,operation:'plan',input,accountRevision:account.revision,catalogDigest:prepared.catalogDigest,
     fingerprint,window:access.window,tier:access.tier,starter:access.starter,day,pricing:this.#pricing,reserved,status:'reserved',createdAt:now});
   tx.set(oRef,{active:id});
   tx.set(uRef,{...usage,reserved:sum(usage.reserved,reserved),planCount:planCount+1});
   tx.set(dRef,{count:daily.count+1});
   tx.set(gRef,{...global,outstanding:sum(global.outstanding,reserved)});
   return {id,status:'reserved',replay:false,pricing:this.#pricing};
  });
 }
 async prepareForSend(uid,id){
  const owner=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   const now=this.#now(),r=this.#checkRequest(row(await tx.get(this.#request(id))),owner);
   if(r.status!=='reserved')fail(409,'reservation_not_available');
   const [a,p,o,g]=await Promise.all([tx.get(this.#account(owner)),tx.get(this.#profile(owner)),tx.get(this.#lock(owner)),tx.get(this.#control())]);
   const account=row(a),context=this.#context(account,row(p),owner,r.input,now);
   const access=accessFor(account,owner,r.input,now,this.#billing);
   if(row(g)?.halted!==false||row(o)?.active!==id||account.revision!==r.accountRevision||
     context.fingerprint!==r.fingerprint||!accessMatches(access,r))fail(409,'plan_context_changed');
   return context.prepared;
  });
 }
 async releaseUnsent(uid,id){
  const owner=ownerKey(uid),rRef=this.#request(id);
  return this.#db.runTransaction(async tx=>{
   const r=this.#checkRequest(row(await tx.get(rRef)),owner);
   if(r.status==='released')return {status:'released'};
   if(r.status!=='reserved'||!validInt(r.reserved,1))fail(409,'reservation_not_available');
   const oRef=this.#lock(owner),uRef=this.#usage(owner,r.window),dRef=this.#day(owner,r.day),gRef=this.#control();
   const [o,u,d,g]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(dRef),tx.get(gRef)]);
   const usage=checked(u,{},fields),daily=checked(d,{},['count']),global=checked(g,{},['outstanding']);
   if(row(o)?.active!==id||!validInt(usage.planCount,1,8)||daily.count<1||usage.reserved<r.reserved||global.outstanding<r.reserved)fail(503,'ledger_integrity_error');
   tx.set(rRef,{...r,status:'released',releasedAt:this.#now()});
   tx.set(oRef,{active:null});
   tx.set(uRef,{...usage,reserved:usage.reserved-r.reserved,planCount:usage.planCount-1});
   tx.set(dRef,{count:daily.count-1});
   tx.set(gRef,{...global,outstanding:global.outstanding-r.reserved});
   return {status:'released'};
  });
 }
 async unknown(uid,id){
  const owner=ownerKey(uid),ref=this.#request(id);
  await this.#db.runTransaction(async tx=>{
   const r=this.#checkRequest(row(await tx.get(ref)),owner);
   if(r.status==='reserved')tx.set(ref,{...r,status:'unknown'});
  });
 }
 async settle(uid,id,result){
  const owner=ownerKey(uid),rRef=this.#request(id),aRef=this.#account(owner),pRef=this.#profile(owner);
  return this.#db.runTransaction(async tx=>{
   const now=this.#now(),r=this.#checkRequest(row(await tx.get(rRef)),owner);
   if(!['reserved','unknown'].includes(r.status))return {status:r.status,replay:true};
   if(!validInt(r.reserved,1))fail(503,'ledger_integrity_error');
   const price=validatePricing(r.pricing),actual=estimatedCost(price,result?.usage?.inputTokens,result?.usage?.outputTokens);
   const oRef=this.#lock(owner),uRef=this.#usage(owner,r.window),gRef=this.#control(),mRef=this.#month(now);
   const [o,u,g,m,a,p]=await Promise.all([tx.get(oRef),tx.get(uRef),tx.get(gRef),tx.get(mRef),tx.get(aRef),tx.get(pRef)]);
   const usage=checked(u,{},fields),global=checked(g,{},['outstanding']),monthly=checked(m,{spent:0},['spent']);
   if(row(o)?.active!==id||usage.reserved<r.reserved||global.outstanding<r.reserved)fail(503,'ledger_integrity_error');
   const over=actual>r.reserved||result.usage.inputTokens>price.inputCeiling||result.usage.outputTokens>price.outputLimit;
   const account=row(a);let planRow=null,trialActivated=false,trialExpiresAt=null;
   try{
    const {prepared,fingerprint}=this.#context(account,row(p),owner,r.input,now),access=accessFor(account,owner,r.input,now,this.#billing);
    if(!over&&global.halted===false&&account.revision===r.accountRevision&&fingerprint===r.fingerprint&&accessMatches(access,r)&&result.selection){
     const planId='plan-'+id.slice(0,40),plan=buildSelectedPlan(prepared,result.selection,planId);
     if(r.starter&&!validInt(account.revision+1,1))fail(503,'account_integrity_error');
     planRow={ownerKey:owner,planId,profileRevision:r.input.expectedProfileRevision,catalogVersion:prepared.catalogVersion,
      catalogDigest:prepared.catalogDigest,source:'ai_selection',plan,createdAt:now};
     if(r.starter){trialActivated=true;trialExpiresAt=now+TRIAL_MS}
    }
   }catch{/* Withhold invalid or stale plan; settle known usage. */}
   if(planRow){
    tx.set(this.#plan(owner,planRow.planId),planRow);
    tx.set(this.#active(owner),{ownerKey:owner,planId:planRow.planId});
    if(trialActivated)tx.set(aRef,{...account,revision:account.revision+1,trial:{everUsed:true,planId:planRow.planId,startedAt:now,expiresAt:trialExpiresAt}});
   }
   const settled={...r,status:'settled',settledAt:now,estimatedMilliKrw:actual,planId:planRow?.planId??null,trialActivated,trialExpiresAt};
   tx.set(rRef,settled);tx.set(oRef,{active:null});
   tx.set(uRef,{...usage,reserved:usage.reserved-r.reserved,spent:sum(usage.spent,actual)});
   tx.set(mRef,{spent:sum(monthly.spent,actual)});
   tx.set(gRef,{outstanding:global.outstanding-r.reserved,halted:global.halted!==false||over});
   return planRow?this.#result(settled,planRow,false):{status:'settled',plan:null,replay:false,trialActivated:false};
  });
 }
 async current(uid){
  const owner=ownerKey(uid);
  return this.#db.runTransaction(async tx=>{
   const [a,p,active]=await Promise.all([tx.get(this.#account(owner)),tx.get(this.#profile(owner)),tx.get(this.#active(owner))]);
   const account=row(a),profile=row(p),pointer=row(active);
   // Existing local plan/record use does not require paid entitlement or a new external AI call.
   if(!account||account.ownerKey!==owner||account.active!==true||account.adultConfirmed!==true||
     account.termsAccepted!==true||account.privacyAccepted!==true||account.healthDataAccepted!==true||account.consentVersion!=='v1')fail(403,'account_or_health_consent_required');
   if(!pointer)return {status:'none'};
   if(pointer.ownerKey!==owner||typeof pointer.planId!=='string')fail(503,'plan_integrity_error');
   const plan=row(await tx.get(this.#plan(owner,pointer.planId)));
   if(!plan||plan.ownerKey!==owner||plan.planId!==pointer.planId)fail(503,'plan_integrity_error');
   if(!profile||profile.ownerKey!==owner||profile.revision!==plan.profileRevision)return {status:'review_required'};
   // Re-evaluate the current catalog and restrictions before delivering an executable plan.
   try{
    const v=validateProfile(profile.profile);
    // No new external AI operation: existing plan read is allowed after external AI consent withdrawal.
    const prepared=this.#prepare({profile:{...v,externalAiAccepted:true},startDate:plan.plan.days[0].date,
     visitOffsets:plan.plan.days.flatMap((d,i)=>d.type==='workout'?[i]:[]),activeSymptoms:false});
    if(prepared.catalogDigest!==plan.catalogDigest)return {status:'review_required'};
   }catch{return {status:'review_required'}}
   return {status:'ready',plan:plan.plan,catalogVersion:plan.catalogVersion};
  });
 }
}
export function createPlanHandler({verifyIdentity,ledger,provider}){
 return async request=>{
  if(request?.method==='GET'&&request.path==='/v1/plans/current')return ledger.current(await verifyIdentity(request.headers));
  if(request?.method!=='POST'||request.path!=='/v1/ai/plan')fail(404,'unknown_ai_route');
  const uid=await verifyIdentity(request.headers),r=await ledger.reserve(uid,request.body);
  if(r.replay){const {id,...safe}=r;return safe}
  let prepared;
  try{prepared=await ledger.prepareForSend(uid,r.id)}
  catch(e){await ledger.releaseUnsent(uid,r.id);throw e}
  let result;
  try{result=await provider(prepared,r.pricing)}
  catch{await ledger.unknown(uid,r.id);fail(503,'provider_result_unknown')}
  return ledger.settle(uid,r.id,result);
 };
}
