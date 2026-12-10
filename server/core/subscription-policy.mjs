// Server-only contract for normalized Play verification results. No Google API client,
// purchase token, acknowledge call or production entitlement writes in FP-12A.
import {PolicyError,TRIAL_MS} from './policy.mjs';
const reject=(status,code)=>{throw new PolicyError(status,code);};
const allowed=new Map([
 ['SUBSCRIPTION_STATE_ACTIVE','paid_active'],
 ['SUBSCRIPTION_STATE_IN_GRACE_PERIOD','paid_grace'],
 ['SUBSCRIPTION_STATE_CANCELED','paid_canceled']
]);
const blocked=new Map([
 ['SUBSCRIPTION_STATE_PENDING','pending'],
 ['SUBSCRIPTION_STATE_PAUSED','paused'],
 ['SUBSCRIPTION_STATE_ON_HOLD','hold'],
 ['SUBSCRIPTION_STATE_EXPIRED','expired'],
 ['SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED','pending_canceled']
]);
const hash=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const instant=v=>Number.isSafeInteger(v)&&v>=0;
export const TARGET_PRICE_KRW=9900;
export const MAX_VERIFICATION_AGE_MS=15*60*1000;

export function classifyVerifiedPlay(snapshot,config,now){
  if(!instant(now))reject(400,'invalid_server_clock');
  if(!config||config.packageName!=='com.haebi.fitpartner'||typeof config.productId!=='string'||!config.productId||
     typeof config.basePlanId!=='string'||!config.basePlanId||!hash(config.accountDigest))reject(503,'billing_config_required');
  if(!snapshot||snapshot.packageName!==config.packageName||
    snapshot.productId!==config.productId||snapshot.basePlanId!==config.basePlanId||
    snapshot.accountDigest!==config.accountDigest||!hash(snapshot.tokenDigest))reject(403,'purchase_binding_mismatch');
  if(snapshot.testPurchase!==false)reject(403,'test_purchase_not_production');
  if(!instant(snapshot.verifiedAt)||snapshot.verifiedAt>now||now-snapshot.verifiedAt>MAX_VERIFICATION_AGE_MS)return {state:'verification_required',aiAllowed:false};
  // Explicit refund/revocation is authoritative over all other lifecycle states.
  if(snapshot.revoked===true)return {state:'revoked',aiAllowed:false};
  if(snapshot.revoked!==false)return {state:'verification_required',aiAllowed:false};
  const disabled=blocked.get(snapshot.subscriptionState);
  if(disabled)return {state:disabled,aiAllowed:false};
  const state=allowed.get(snapshot.subscriptionState);
  if(!state)return {state:'verification_required',aiAllowed:false};
  if(snapshot.acknowledgementState!=='ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED')return {state:'acknowledgement_required',aiAllowed:false};
  if(!instant(snapshot.startAt)||snapshot.startAt>now||!instant(snapshot.expiresAt)||snapshot.expiresAt<=snapshot.startAt)return {state:'verification_required',aiAllowed:false};
  if(snapshot.expiresAt<=now)return {state:'expired',aiAllowed:false};
  return {state,aiAllowed:true,expiresAt:snapshot.expiresAt,verifiedAt:snapshot.verifiedAt};
}

/** Development-only registry of trusted fixture results, not Play API verification. */
export class FixturePurchaseRegistry {
  #rows=new Map();#current=new Map();
  apply(owner,snapshot,config,now){
    if(typeof owner!=='string'||!/^fixture-[a-zA-Z0-9_-]{1,100}$/.test(owner))reject(401,'fixture_identity_required');
    const decision=classifyVerifiedPlay(snapshot,config,now);
    // Do not write any stale/unverified snapshot over a newer authoritative result.
    if(decision.state==='verification_required')reject(409,'verification_required');
    const key=snapshot.tokenDigest;
    const old=this.#rows.get(key);
    if(old&&old.owner!==owner)reject(409,'purchase_already_bound');
    if(old?.replaced)reject(409,'purchase_replaced');
    const previous=this.#current.get(owner);
    const linked=snapshot.linkedTokenDigest??null;
    if(linked!==null&&(!hash(linked)||linked===key))reject(400,'invalid_linked_token');
    if(linked!==null){
      const link=this.#rows.get(linked);
      if(!link||link.owner!==owner)reject(409,'linked_purchase_owner_unknown');
      if(link.replaced&&previous!==key)reject(409,'linked_purchase_replaced');
      if(previous!==linked&&previous!==key)reject(409,'linked_purchase_not_current');
    }
    if(previous&&previous!==key&&linked!==previous)reject(409,'replacement_verification_required');
    if(old&&snapshot.verifiedAt<old.snapshot.verifiedAt)reject(409,'stale_verification');
    const fingerprint=JSON.stringify([snapshot.packageName,snapshot.productId,snapshot.basePlanId,snapshot.accountDigest,snapshot.tokenDigest,linked,snapshot.verifiedAt,snapshot.subscriptionState,snapshot.acknowledgementState,snapshot.startAt??null,snapshot.expiresAt??null,snapshot.revoked,snapshot.testPurchase]);
    if(old&&snapshot.verifiedAt===old.snapshot.verifiedAt){
      if(old.fingerprint!==fingerprint)reject(409,'conflicting_verification');
      return {...decision,replay:true};
    }
    if(linked&&decision.aiAllowed&&previous===linked){
      const prior=this.#rows.get(linked);
      this.#rows.set(linked,{...prior,replaced:true});
      this.#current.set(owner,key);
    }else if(!previous||previous===key){
      this.#current.set(owner,key);
    }
    // Pending replacement cannot revoke a still-valid existing subscription.
    this.#rows.set(key,{owner,snapshot:structuredClone(snapshot),fingerprint,replaced:false});
    return {...decision,replay:false};
  }
  // Trusted emulator snapshot only; never restore from an untrusted request.
  exportSnapshot(){return structuredClone({schema:1,rows:[...this.#rows],current:[...this.#current]});}
  static restoreSnapshot(value){
    const registry=new FixturePurchaseRegistry();
    if(value===null)return registry;
    if(value?.schema!==1||!Array.isArray(value.rows)||!Array.isArray(value.current)||value.rows.length>500||value.current.length>500)
      throw Error('Invalid internal purchase snapshot');
    registry.#rows=new Map(structuredClone(value.rows));registry.#current=new Map(structuredClone(value.current));
    return registry;
  }
  get(owner,config,now){
    const key=this.#current.get(owner),row=key?this.#rows.get(key):null;
    if(!row||row.replaced)return {state:'none',aiAllowed:false};
    return classifyVerifiedPlay(row.snapshot,config,now);
  }
}

/** Server-signed/persisted trial timestamps only; never derive a grant from device time. */
export function resolveServiceAccess({accountActive,adult,aiConsent,trial,paid,now}){
  if(!instant(now))reject(400,'invalid_server_clock');
  const base={localRecordsAllowed:accountActive===true,exportDeleteAllowed:accountActive===true,autoCharge:false};
  if(accountActive!==true||adult!==true||aiConsent!==true)return {...base,aiAllowed:false,state:'consent_required'};
  if(paid?.aiAllowed===true&&allowed.has(({paid_active:'SUBSCRIPTION_STATE_ACTIVE',paid_grace:'SUBSCRIPTION_STATE_IN_GRACE_PERIOD',paid_canceled:'SUBSCRIPTION_STATE_CANCELED'})[paid.state])&&instant(paid.expiresAt)&&paid.expiresAt>now&&instant(paid.verifiedAt)&&paid.verifiedAt<=now&&now-paid.verifiedAt<=MAX_VERIFICATION_AGE_MS)
    return {...base,aiAllowed:true,state:paid.state,expiresAt:paid.expiresAt};
  // Explicit paid revocation/hold/expiry is not an opportunity to grant a second trial.
  if(paid&&paid.state!=='none')return {...base,aiAllowed:false,state:paid.state};
  if(trial?.everUsed===true&&typeof trial.planId==='string'&&trial.planId&&instant(trial.startedAt)&&instant(trial.expiresAt)&&trial.expiresAt-trial.startedAt===TRIAL_MS&&trial.startedAt<=now){
    if(trial.expiresAt>now)return {...base,aiAllowed:true,state:'trial_active',expiresAt:trial.expiresAt};
    return {...base,aiAllowed:false,state:'trial_expired'};
  }
  return {...base,aiAllowed:false,state:'trial_not_started'};
}
