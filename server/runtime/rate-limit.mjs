import {digest,ownerKey,validInt,fail} from './runtime-contract.mjs';
// Provisional per-account request rates, independent of AI quota. Hosting must also apply IP/edge abuse limits.
const limits=Object.freeze({profile:8,plan:4,report:4,billing:4,photo:8,mealText:4,mealPhoto:4,community:20,moderator:12,records:10,recordsBulk:90,challenge:20,privacyExport:40});
export class RuntimeRateLimiter{
  #db;#clock;
  constructor(db,{clock=()=>Date.now()}={}){
    if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw Error('Firestore required');
    this.#db=db;this.#clock=clock;
  }
  async check(uid,scope){
    if(!Object.hasOwn(limits,scope))fail(503,'unknown_rate_scope');
    const owner=ownerKey(uid),ref=this.#db.doc('runtimeRateLimits/'+digest([owner,scope]));
    return this.#db.runTransaction(async tx=>{
      const now=this.#clock();
      if(!validInt(now,0,Number.MAX_SAFE_INTEGER))fail(503,'invalid_clock');
      const bucket=Math.floor(now/60000),prior=await tx.get(ref);
      const old=prior.exists?prior.data():{bucket,count:0};
      if(!validInt(old.bucket)||!validInt(old.count)||old.bucket>bucket)fail(503,'rate_integrity_error');
      const count=old.bucket===bucket?old.count:0;
      if(count>=limits[scope])fail(429,'rate_limit');
      tx.set(ref,{bucket,count:count+1});
      return true;
    });
  }
}
