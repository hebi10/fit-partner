import {createHash} from 'node:crypto';
import {ownerKey,digest,exact,validInt,validateBillingConfig,fail} from './runtime-contract.mjs';
import {classifyVerifiedPlay} from '../core/subscription-policy.mjs';
import {eligibleForAcknowledgement} from './play-acknowledgement.mjs';

const isDigest=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const validToken=v=>typeof v==='string'&&v.length>=16&&v.length<=4096&&/^[A-Za-z0-9._~:+/-]+$/.test(v);
// Only an explicitly terminal, previously server-verified token can be replaced without a link.
function terminalPrevious(account,owner){
 const p=account?.paid;
 return account?.billingInvalidated!==true&&p?.accountDigest===owner&&p.testPurchase===false&&
  (p.revoked===true||['SUBSCRIPTION_STATE_EXPIRED','SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED'].includes(p.subscriptionState));
}
const fields=['packageName','productId','basePlanId','accountDigest','tokenDigest','linkedTokenDigest','verifiedAt','startAt','expiresAt','subscriptionState','acknowledgementState','revoked','testPurchase'];
/** Runtime per-token binding, authoritative account projection, no raw token storage.
 * Reader must perform Google API verification and trusted revocation reconciliation.
 * Not a purchase initiation/acknowledgement or background RTDN listener.
 */
export class RuntimeBillingSync{
  #db;#read;#billing;#clock;#ack;
  constructor(db,{enabled=false,reader,billing,acknowledge=null,clock=()=>Date.now()}){
    if(enabled!==true)fail(503,'billing_sync_disabled');
    if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function'||typeof reader!=='function')throw Error('Runtime billing dependencies required');
    if(acknowledge!==null&&typeof acknowledge!=='function')throw Error('Invalid acknowledgement adapter');
    this.#db=db;this.#read=reader;this.#billing=validateBillingConfig(billing);this.#clock=clock;this.#ack=acknowledge;
  }
  #account(owner){return this.#db.doc('runtimeAccounts/'+owner)}
  #binding(token){if(!isDigest(token))fail(502,'invalid_purchase_binding');return this.#db.doc('runtimePurchaseBindings/'+token)}
  async refresh(uid,body){
    if(!exact(body,['purchaseToken'])||!validToken(body.purchaseToken))fail(400,'invalid_purchase_request');
    const owner=ownerKey(uid),accountRef=this.#account(owner);
    const priorAccount=await accountRef.get();
    if(!priorAccount.exists||priorAccount.data().ownerKey!==owner||priorAccount.data().active!==true)fail(403,'account_required');
    const config={...this.#billing,accountDigest:owner};
    const read=async()=>{
      const verified=await this.#read(body.purchaseToken,config);
      const snapshot=Object.fromEntries(fields.filter(k=>Object.hasOwn(verified.snapshot??{},k)).map(k=>[k,verified.snapshot[k]]));
      if(!isDigest(snapshot.tokenDigest)||snapshot.tokenDigest!==createHash('sha256').update(body.purchaseToken,'utf8').digest('hex')||snapshot.accountDigest!==owner)fail(403,'purchase_binding_mismatch');
      return snapshot;
    };
    const snapshot=await read();
    const result=await this.#persist(owner,snapshot,config);
    if(this.#ack===null||result.state!=='acknowledgement_required'||!eligibleForAcknowledgement(snapshot,config,this.#clock()))return result;
    if(!await this.#claimAck(owner,snapshot,config))return result;
    // Even a failed/ambiguous acknowledgement may have succeeded remotely. Only a fresh GET can decide.
    try{await this.#ack(body.purchaseToken,config,snapshot)}catch{/* No blind write retry. */}
    const latest=await read();
    return this.#persist(owner,latest,config);
  }
  async #claimAck(owner,snapshot,config){
    const tokenRef=this.#binding(snapshot.tokenDigest),accountRef=this.#account(owner);
    return this.#db.runTransaction(async tx=>{
      const now=this.#clock(),[a,t]=await Promise.all([tx.get(accountRef),tx.get(tokenRef)]);
      const account=a.exists?a.data():null,token=t.exists?t.data():null;
      if(!account||account.active!==true||account.ownerKey!==owner||!token||token.owner!==owner||token.replaced===true||
         token.fingerprint!==digest(snapshot)||!eligibleForAcknowledgement(snapshot,config,now))return false;
      const current=account.paid?.tokenDigest;
      if(current!==snapshot.tokenDigest&&current!==snapshot.linkedTokenDigest&&!terminalPrevious(account,owner))return false;
      if(account.billingInvalidated===true&&snapshot.verifiedAt<=account.billingInvalidatedAt)return false;
      // Bound concurrent attempts. After uncertainty the caller must query Play again before a later attempt.
      if(validInt(token.ackAttemptAt,0,Number.MAX_SAFE_INTEGER)&&now-token.ackAttemptAt<120000)return false;
      tx.set(tokenRef,{...token,ackAttemptAt:now});
      return true;
    });
  }
  async #persist(owner,snapshot,config){
    const accountRef=this.#account(owner);
    const initialDecision=classifyVerifiedPlay(snapshot,config,this.#clock());
    if(initialDecision.state==='verification_required')fail(409,'billing_reverification_required');
    const tokenRef=this.#binding(snapshot.tokenDigest);
    return this.#db.runTransaction(async tx=>{
      const now=this.#clock(),[a,t]=await Promise.all([tx.get(accountRef),tx.get(tokenRef)]);
      if(!a.exists||a.data().ownerKey!==owner||a.data().active!==true)fail(403,'account_required');
      const account=a.data(),token=t.exists?t.data():null;
      if(account.billingInvalidated===true&&(!validInt(account.billingInvalidatedAt,0,Number.MAX_SAFE_INTEGER)||snapshot.verifiedAt<=account.billingInvalidatedAt))fail(409,'stale_verification');
      if(token&&(token.owner!==owner||token.replaced===true))fail(409,'purchase_binding_conflict');
      if(token&&snapshot.verifiedAt<token.verifiedAt)fail(409,'stale_verification');
      const fingerprint=digest(snapshot);
      if(token&&snapshot.verifiedAt===token.verifiedAt&&token.fingerprint!==fingerprint)fail(409,'conflicting_verification');
      const decision=classifyVerifiedPlay(snapshot,config,now);
      if(decision.state==='verification_required')fail(409,'billing_reverification_required');
      const current=account.paid?.tokenDigest??null;
      let linkedRef=null,linked=null;
      if(snapshot.linkedTokenDigest!==undefined){
        if(snapshot.linkedTokenDigest===snapshot.tokenDigest)fail(409,'purchase_binding_conflict');
        linkedRef=this.#binding(snapshot.linkedTokenDigest);const old=await tx.get(linkedRef);linked=old.exists?old.data():null;
        if(!linked||linked.owner!==owner||current!==snapshot.linkedTokenDigest&&current!==snapshot.tokenDigest)fail(409,'linked_purchase_conflict');
        if(linked.replaced===true&&current!==snapshot.tokenDigest)fail(409,'linked_purchase_conflict');
      }
      if(current&&current!==snapshot.tokenDigest&&snapshot.linkedTokenDigest!==current){
        if(snapshot.linkedTokenDigest!==undefined||!terminalPrevious(account,owner))fail(409,'replacement_verification_required');
        linkedRef=this.#binding(current);
        const previous=await tx.get(linkedRef);linked=previous.exists?previous.data():null;
        if(!linked||linked.owner!==owner||linked.replaced===true)fail(409,'linked_purchase_conflict');
      }
      if(token&&token.verifiedAt===snapshot.verifiedAt&&current===snapshot.tokenDigest&&account.billingInvalidated!==true&&digest(account.paid)===fingerprint)
        return {state:decision.state,verifiedUntil:decision.expiresAt??null,replay:true};
      const switchCurrent=!current||current===snapshot.tokenDigest||decision.aiAllowed;
      tx.set(tokenRef,{owner,verifiedAt:snapshot.verifiedAt,fingerprint,replaced:false,...(token?.ackAttemptAt!==undefined?{ackAttemptAt:token.ackAttemptAt}:{})});
      if(switchCurrent){
        if(!validInt(account.revision,1)||!validInt(account.revision+1,1))fail(503,'account_integrity_error');
        if(current&&current!==snapshot.tokenDigest&&linkedRef)tx.set(linkedRef,{...linked,replaced:true});
        tx.set(accountRef,{...account,revision:account.revision+1,paid:snapshot,everPurchased:true,billingInvalidated:false});
        return {state:decision.state,verifiedUntil:decision.expiresAt??null};
      }
      // Pending replacement cannot overwrite the current verified entitlement.
      return {state:decision.state,replacementPending:true};
    });
  }
  /** Trusted RTDN worker only, after authenticated event validation. Block old projection until verified refresh. */
  async invalidate(tokenDigest){
    const ref=this.#binding(tokenDigest);
    return this.#db.runTransaction(async tx=>{
      const t=await tx.get(ref);
      if(!t.exists||t.data().replaced===true)return false;
      const owner=t.data().owner;
      if(!isDigest(owner))fail(503,'purchase_binding_integrity_error');
      const accountRef=this.#account(owner),a=await tx.get(accountRef);
      if(!a.exists||a.data().paid?.tokenDigest!==tokenDigest)return false;
      const row=a.data();
      if(!validInt(row.revision,1)||!validInt(row.revision+1,1))fail(503,'account_integrity_error');
      tx.set(accountRef,{...row,billingInvalidated:true,billingInvalidatedAt:this.#clock(),revision:row.revision+1});
      return true;
    });
  }
}
export function createBillingRefreshHandler({verifyIdentity,sync}){
  return async ({method,path,headers,body})=>{
    if(method!=='POST'||path!=='/v1/billing/refresh')fail(404,'unknown_billing_route');
    return sync.refresh(await verifyIdentity(headers),body);
  };
}
