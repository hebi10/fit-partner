import {createHash} from 'node:crypto';
import {PolicyError,TRIAL_MS} from '../core/policy.mjs';
import {classifyVerifiedPlay} from '../core/subscription-policy.mjs';

export const fail=(status,code)=>{throw new PolicyError(status,code)};
function canonical(value){
  if(Array.isArray(value))return value.map(canonical);
  if(value&&typeof value==='object')return Object.fromEntries(Object.keys(value).sort().map(k=>[k,canonical(value[k])]));
  return value;
}
export const digest=value=>createHash('sha256').update(JSON.stringify(canonical(value))).digest('hex');
export const ownerKey=uid=>{
  if(typeof uid!=='string'||!uid||uid.length>128)fail(401,'unauthenticated');
  return digest(['owner',uid]);
};
export const validInt=(v,min=0,max=1_000_000_000_000)=>Number.isSafeInteger(v)&&v>=min&&v<=max;
export const exact=(v,keys)=>v&&typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).sort().join('|')===[...keys].sort().join('|');
export const requestKey=v=>typeof v==='string'&&/^[A-Za-z0-9_-]{12,80}$/.test(v);
export const FACT_IDS=Object.freeze(['workout','sets','coverage','weight','weight_change','sleep','water','condition','nutrition','safety']);
export function normalizeFactIds(ids){
  if(!Array.isArray(ids)||ids.length<1||ids.length>FACT_IDS.length||new Set(ids).size!==ids.length||ids.some(x=>!FACT_IDS.includes(x)))fail(422,'invalid_report_facts');
  return FACT_IDS.filter(x=>ids.includes(x));
}
export function periodKey(value){
  if(typeof value!=='string')fail(422,'invalid_report_period');
  if(/^day:\d{4}-\d{2}-\d{2}$/.test(value)){
    const date=value.slice(4),time=Date.parse(date+'T00:00:00Z');
    if(Number.isFinite(time)&&new Date(time).toISOString().slice(0,10)===date)return value;
  }else if(/^month:\d{4}-(0[1-9]|1[0-2])$/.test(value)||/^week:\d{4}-W(0[1-9]|[1-4]\d|5[0-3])$/.test(value))return value;
  fail(422,'invalid_report_period');
}
export function accountConsent(account,owner){
  if(!account||account.ownerKey!==owner||!validInt(account.revision,1)||account.active!==true||
      account.adultConfirmed!==true||account.termsAccepted!==true||account.privacyAccepted!==true||
      account.healthDataAccepted!==true||account.externalAiAccepted!==true||account.consentVersion!=='v1')
    fail(403,'consent_or_account_required');
}
export function readAccess(account,owner,now,billing){
  accountConsent(account,owner);
  if(!validInt(now,0,Number.MAX_SAFE_INTEGER-TRIAL_MS))fail(503,'invalid_clock');
  // A previously purchased account never receives an automatic fallback trial.
  if(account.paid||account.everPurchased===true){
    if(account.billingInvalidated===true||!account.paid)fail(403,'billing_reverification_required');
    const result=classifyVerifiedPlay(account.paid,{...billing,accountDigest:owner},now);
    if(!result.aiAllowed)fail(403,'entitlement_required');
    return {tier:'paid',window:'paid:'+new Date(now).toISOString().slice(0,7),maxReports:36,budget:1_000_000};
  }
  const t=account.trial;
  if(t?.everUsed===true&&typeof t.planId==='string'&&t.planId&&validInt(t.startedAt,0,now)&&
     validInt(t.expiresAt,now+1,Number.MAX_SAFE_INTEGER)&&t.expiresAt-t.startedAt===TRIAL_MS)
    return {tier:'trial',window:'trial',maxReports:1,budget:500_000};
  fail(403,'entitlement_required');
}
export function validateBillingConfig(b){
  if(b?.packageName!=='com.haebi.fitpartner'||typeof b.productId!=='string'||!/^[a-z0-9._]{1,100}$/.test(b.productId)||
     typeof b.basePlanId!=='string'||!/^[a-z0-9-]{1,63}$/.test(b.basePlanId))fail(503,'billing_config_required');
  return {packageName:b.packageName,productId:b.productId,basePlanId:b.basePlanId};
}
export function validatePricing(p){
  if(!p||typeof p.version!=='string'||!/^[A-Za-z0-9._-]{1,64}$/.test(p.version)||
     typeof p.model!=='string'||!/^[a-zA-Z0-9._-]{1,100}$/.test(p.model)||
     !validInt(p.inputMilliKrwPerMillion,1)||!validInt(p.outputMilliKrwPerMillion,1)||
     !validInt(p.inputCeiling,256,2_000_000)||!validInt(p.outputLimit,64,4096)||
     !validInt(p.globalMonthlyBudgetMilliKrw,1))fail(503,'reviewed_pricing_required');
  return Object.freeze({version:p.version,model:p.model,inputMilliKrwPerMillion:p.inputMilliKrwPerMillion,
      outputMilliKrwPerMillion:p.outputMilliKrwPerMillion,inputCeiling:p.inputCeiling,outputLimit:p.outputLimit,
      globalMonthlyBudgetMilliKrw:p.globalMonthlyBudgetMilliKrw});
}
// Conservative configured KRW estimate (full input rate, no caching discount).
// Not an invoice; an over-reservation triggers a global halt pending reconciliation.
export function estimatedCost(p,input,output){
  if(!validInt(input,0,100_000_000)||!validInt(output,0,100_000_000))fail(502,'invalid_provider_usage');
  const value=(BigInt(input)*BigInt(p.inputMilliKrwPerMillion)+BigInt(output)*BigInt(p.outputMilliKrwPerMillion)+999_999n)/1_000_000n;
  if(value>1_000_000_000_000n)fail(502,'provider_usage_overflow');
  return Math.max(1,Number(value));
}
