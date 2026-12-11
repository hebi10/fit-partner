import {digest,ownerKey,validInt,requestKey,exact,normalizeFactIds,periodKey,readAccess,validatePricing,validateBillingConfig,estimatedCost,fail} from './runtime-contract.mjs';

function checkedRow(snapshot,defaults,fields){
  const row=snapshot.exists?snapshot.data():defaults;
  for(const name of fields)if(!validInt(row[name]))fail(503,'ledger_integrity_error');
  return row;
}
const month=now=>new Date(now).toISOString().slice(0,7);
const sum=(a,b)=>{const n=a+b;if(!validInt(n))fail(503,'ledger_integrity_error');return n;};
const REPORT_ID=/^[A-Za-z0-9_-]{8,100}$/;

/** Per-owner, per-period, per-request Firestore ledger, not the bounded demo snapshot.
 * All clients denied by existing Firestore rules. No provider calls inside transactions.
 * A single global control row deliberately serializes reservations to enforce the operator cap.
 */
export class RuntimeReportLedger{
  #db;#pricing;#billing;#clock;
  constructor(db,{pricing,billing,clock=()=>Date.now()}){
    if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw Error('Firestore required');
    this.#db=db;this.#pricing=validatePricing(pricing);this.#billing=validateBillingConfig(billing);this.#clock=clock;
  }
  #ref(path){return this.#db.doc(path)}
  #account(owner){return this.#ref('runtimeAccounts/'+owner)}
  #report(owner,id){return this.#ref('runtimeReports/'+digest([owner,id]))}
  #request(id){return this.#ref('runtimeAiRequests/'+id)}
  #owner(owner){return this.#ref('runtimeAiOwners/'+owner)}
  #usage(owner,window){return this.#ref('runtimeAiUsage/'+digest([owner,window]))}
  #period(owner,key){return this.#ref('runtimeAiReportPeriods/'+digest([owner,key]))}
  #global(){return this.#ref('runtimeAiControl/global')}
  #monthly(now){return this.#ref('runtimeAiMonths/'+month(now))}
  #reportFacts(row,owner,id){
    if(!row.exists)fail(404,'report_not_found');
    const r=row.data();
    if(r.ownerKey!==owner||r.reportId!==id||r.ready!==true||!validInt(r.revision,1))fail(404,'report_not_found');
    return {revision:r.revision,period:periodKey(r.periodKey),facts:normalizeFactIds(r.factIds)};
  }
  async reserveLocal(uid,input){
    if(!exact(input,['periodKey','factIds','requestKey'])||!requestKey(input.requestKey))fail(400,'invalid_local_report_request');
    const period=periodKey(input.periodKey),facts=normalizeFactIds(input.factIds);
    // These IDs describe device-calculated fact availability, not server-verified measurements.
    const reportId='local-'+digest(['local-report-v1',period,facts]);
    return this.#reserve(uid,{reportId,requestKey:input.requestKey},{period,facts});
  }
  async reserve(uid,input){return this.#reserve(uid,input,null)}
  async #reserve(uid,input,local){
    if(!exact(input,['reportId','requestKey'])||typeof input.reportId!=='string'||!REPORT_ID.test(input.reportId)||!requestKey(input.requestKey))fail(400,'invalid_report_request');
    const owner=ownerKey(uid),id=digest([owner,input.requestKey]),accountRef=this.#account(owner),reportRef=this.#report(owner,input.reportId),requestRef=this.#request(id);
    return this.#db.runTransaction(async tx=>{
      const now=this.#clock();
      const [a,r,prior]=await Promise.all([tx.get(accountRef),tx.get(reportRef),tx.get(requestRef)]);
      const account=a.exists?a.data():null;
      const access=readAccess(account,owner,now,this.#billing);
      const report=local&&!r.exists?{revision:1,period:local.period,facts:local.facts}:this.#reportFacts(r,owner,input.reportId);
      if(local&&r.exists&&(r.data().source!=='device_fact_availability'||report.period!==local.period||
          JSON.stringify(report.facts)!==JSON.stringify(local.facts)))fail(409,'report_context_changed');
      if(access.tier==='trial'&&!report.period.startsWith('week:'))fail(403,'trial_weekly_report_only');
      const fingerprint=digest([input.reportId,report.revision,report.period,report.facts,account.revision]);
      if(prior.exists){
        const old=prior.data();
        if(old.owner!==owner||(old.operation!==undefined&&old.operation!=='report')||old.fingerprint!==fingerprint||(local&&!r.exists))fail(409,'idempotency_conflict');
        return {id,status:old.status,replay:true,...(old.status==='settled'&&Array.isArray(old.factIds)?{factIds:old.factIds}:{})};
      }
      const ownerRef=this.#owner(owner),usageRef=this.#usage(owner,access.window),periodRef=this.#period(owner,report.period),globalRef=this.#global(),monthlyRef=this.#monthly(now);
      const [o,u,p,g,m]=await Promise.all([tx.get(ownerRef),tx.get(usageRef),tx.get(periodRef),tx.get(globalRef),tx.get(monthlyRef)]);
      const lock=o.exists?o.data():{active:null};
      const usage=checkedRow(u,{spent:0,reserved:0,count:0},['spent','reserved','count']);
      const global=checkedRow(g,{outstanding:0,halted:false},['outstanding']);
      const monthly=checkedRow(m,{spent:0},['spent']);
      if(lock.active!==null)fail(409,'request_in_flight');
      if(p.exists)fail(409,'report_period_exists');
      if(global.halted!==false)fail(503,'budget_reconciliation_required');
      const reserved=estimatedCost(this.#pricing,this.#pricing.inputCeiling,this.#pricing.outputLimit);
      if(usage.count>=access.maxReports||sum(sum(usage.spent,usage.reserved),reserved)>access.budget||
          sum(sum(monthly.spent,global.outstanding),reserved)>this.#pricing.globalMonthlyBudgetMilliKrw)fail(429,'budget_or_quota_limit');
      const row={operation:'report',owner,reportId:input.reportId,reportRevision:report.revision,accountRevision:account.revision,
        period:report.period,window:access.window,fingerprint,pricing:this.#pricing,reserved,status:'reserved',createdAt:now};
      if(local&&!r.exists)tx.set(reportRef,{ownerKey:owner,reportId:input.reportId,ready:true,revision:1,
        periodKey:report.period,factIds:report.facts,source:'device_fact_availability',createdAt:now});
      tx.set(requestRef,row);
      tx.set(ownerRef,{active:id});
      tx.set(usageRef,{...usage,reserved:sum(usage.reserved,reserved),count:sum(usage.count,1)});
      tx.set(periodRef,{requestId:id});
      tx.set(globalRef,{...global,outstanding:sum(global.outstanding,reserved)});
      return {id,status:'reserved',replay:false,allowedFactIds:report.facts,pricing:this.#pricing};
    });
  }
  async unknown(uid,id){
    const owner=ownerKey(uid),ref=this.#request(id);
    return this.#db.runTransaction(async tx=>{
      const r=await tx.get(ref);
      if(!r.exists||r.data().owner!==owner)fail(404,'reservation_not_found');
      if(r.data().status==='reserved')tx.set(ref,{...r.data(),status:'unknown'});
      // Unknown usage never releases the reservation or permits a second provider call.
      return {status:r.data().status==='reserved'?'unknown':r.data().status};
    });
  }
  async settle(uid,id,result){
    const owner=ownerKey(uid),requestRef=this.#request(id),accountRef=this.#account(owner);
    return this.#db.runTransaction(async tx=>{
      const now=this.#clock(),request=await tx.get(requestRef);
      if(!request.exists||request.data().owner!==owner)fail(404,'reservation_not_found');
      const row=request.data();
      if(!['reserved','unknown'].includes(row.status))return {status:row.status,replay:true};
      const price=validatePricing(row.pricing);
      if(!validInt(row.reserved,1))fail(503,'ledger_integrity_error');
      const actual=estimatedCost(price,result?.usage?.inputTokens,result?.usage?.outputTokens);
      const ownerRef=this.#owner(owner),usageRef=this.#usage(owner,row.window),globalRef=this.#global(),monthlyRef=this.#monthly(now),reportRef=this.#report(owner,row.reportId);
      const [o,u,g,m,a,r]=await Promise.all([tx.get(ownerRef),tx.get(usageRef),tx.get(globalRef),tx.get(monthlyRef),tx.get(accountRef),tx.get(reportRef)]);
      const usage=checkedRow(u,{},['spent','reserved','count']),global=checkedRow(g,{},['outstanding']),monthly=checkedRow(m,{spent:0},['spent']);
      if(!o.exists||o.data().active!==id||usage.reserved<row.reserved||global.outstanding<row.reserved)fail(503,'ledger_integrity_error');
      let factIds=null;
      const over=actual>row.reserved||result.usage.inputTokens>price.inputCeiling||result.usage.outputTokens>price.outputLimit;
      // Charge even if permission was revoked while the provider was executing. Never deliver stale data.
      try{
        const account=a.exists?a.data():null;readAccess(account,owner,now,this.#billing);
        const report=this.#reportFacts(r,owner,row.reportId);
        if(!over&&account.revision===row.accountRevision&&report.revision===row.reportRevision&&
          Array.isArray(result.factIds)&&result.factIds.length>=1&&result.factIds.length<=7&&
          new Set(result.factIds).size===result.factIds.length&&result.factIds.every(x=>report.facts.includes(x))){
          factIds=[...result.factIds];if(report.facts.includes('safety')&&!factIds.includes('safety'))factIds.push('safety');
        }
      }catch{/* result withheld; provider cost still recorded */}
      tx.set(requestRef,{...row,status:'settled',settledAt:now,estimatedMilliKrw:actual,factIds});
      tx.set(ownerRef,{active:null});
      tx.set(usageRef,{...usage,reserved:usage.reserved-row.reserved,spent:sum(usage.spent,actual)});
      tx.set(monthlyRef,{spent:sum(monthly.spent,actual)});
      tx.set(globalRef,{outstanding:global.outstanding-row.reserved,halted:global.halted!==false||over});
      return {status:'settled',factIds,replay:false};
    });
  }
}

/** Only authenticated endpoint adapter. No public UID, provider/model selection, arbitrary prompt or report data. */
export function createReportAiHandler({enabled=false,verifyIdentity,ledger,provider}){
  if(typeof verifyIdentity!=='function'||typeof ledger?.reserve!=='function'||typeof provider!=='function')throw Error('Runtime dependencies required');
  return async ({method,path,headers,body})=>{
    if(enabled!==true)fail(503,'ai_provider_disabled');
    if(method!=='POST'||!['/v1/ai/report-selection','/v1/ai/local-report'].includes(path))fail(404,'unknown_ai_route');
    const uid=await verifyIdentity(headers);
    const reserved=await (path==='/v1/ai/local-report'?ledger.reserveLocal(uid,body):ledger.reserve(uid,body));
    if(reserved.replay)return {status:reserved.status,replay:true,...(reserved.factIds?{factIds:reserved.factIds}:{})};
    let result;
    try{result=await provider(reserved.allowedFactIds,reserved.pricing)}
    catch{await ledger.unknown(uid,reserved.id);fail(503,'provider_result_unknown')}
    // If settlement fails, the durable reservation survives. No automatic second call.
    return ledger.settle(uid,reserved.id,result);
  };
}
