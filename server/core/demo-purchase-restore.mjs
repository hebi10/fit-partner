import {FixturePurchaseRegistry} from './subscription-policy.mjs';
import {PolicyError} from './policy.mjs';
import {assertDemoEnvironment} from './firebase-demo-ledger.mjs';
const fail=(status,code)=>{throw new PolicyError(status,code)};

/** Isolated emulator durable binding; only injected synthetic verifier. Never grants production AI. */
export class DemoPurchaseRestore {
  #db;#verify;#clock;
  constructor(db,{env=process.env,verifyFixturePurchase,clock=()=>Date.now()}={}){
    assertDemoEnvironment(env);
    if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function'||typeof verifyFixturePurchase!=='function')
      throw Error('Fixture verifier and emulator required');
    this.#db=db;this.#verify=verifyFixturePurchase;this.#clock=clock;
  }
  async restore(uid,request,config){
    if(typeof uid!=='string'||!/^fixture-[a-zA-Z0-9_-]{1,100}$/.test(uid))fail(401,'fixture_identity_required');
    if(!request||Object.keys(request).join(',')!=='purchaseReference'||typeof request.purchaseReference!=='string'||
       !/^fixture-[a-zA-Z0-9_-]{12,100}$/.test(request.purchaseReference))fail(400,'fixture_reference_required');
    // Trusted fixture verifier outside the transaction, never a client-provided status.
    const snapshot=await this.#verify(uid,request.purchaseReference,config);
    const ref=this.#db.doc('internalBilling/demoPurchaseBindings');
    return this.#db.runTransaction(async tx=>{
      const row=await tx.get(ref);
      const registry=FixturePurchaseRegistry.restoreSnapshot(row.exists?JSON.parse(row.data().snapshot):null);
      registry.apply(uid,snapshot,config,this.#clock());
      const effective=registry.get(uid,config,this.#clock());
      const serialized=JSON.stringify(registry.exportSnapshot());
      if(Buffer.byteLength(serialized,'utf8')>512*1024)fail(503,'fixture_capacity');
      tx.set(ref,{schema:1,snapshot:serialized});
      return {demoOnly:true,state:effective.state,previewAiAllowed:effective.aiAllowed,expiresAt:effective.expiresAt??null};
    });
  }
}
