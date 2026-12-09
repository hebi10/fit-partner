// Development-only, bounded transaction prototype. NEVER use this layout in production.
import { InMemoryPolicy } from './policy.mjs';
export const DEMO_PROJECT = 'demo-fit-partner-fp05';
export function assertDemoEnvironment(env = process.env) {
  // Firebase CLI supplies a JSON FIREBASE_CONFIG for demo projects. Reject paths, malformed JSON and any other project.
  let cliConfig = null;
  if (env.FIREBASE_CONFIG) {
    try { cliConfig = JSON.parse(env.FIREBASE_CONFIG); } catch { throw new Error('Invalid emulator configuration'); }
    if (!cliConfig || cliConfig.projectId !== DEMO_PROJECT) throw new Error('Non-demo Firebase configuration');
  }
  if (env.GCLOUD_PROJECT !== DEMO_PROJECT ||
      !/^(127\.0\.0\.1|localhost):\d+$/.test(env.FIRESTORE_EMULATOR_HOST ?? '') ||
      !/^(127\.0\.0\.1|localhost):\d+$/.test(env.FIREBASE_AUTH_EMULATOR_HOST ?? '') ||
      env.GOOGLE_APPLICATION_CREDENTIALS) throw new Error('Demo emulators only; cloud access forbidden');
}
export class FirebaseDemoLedger {
  #db; #ref; #options;
  constructor(db, {globalMonthlyBudgetMilliKrw, clock = ()=>Date.now(), env = process.env}) {
    assertDemoEnvironment(env);
    if (typeof db?.runTransaction !== 'function' || typeof db?.doc !== 'function') throw new Error('Firestore adapter required');
    this.#db=db;
    this.#ref=db.doc('internalLedger/demoPolicy');
    this.#options={globalMonthlyBudgetMilliKrw,clock};
    new InMemoryPolicy(this.#options);
  }
  async #transaction(fn) {
    return this.#db.runTransaction(async tx=>{
      const doc=await tx.get(this.#ref);
      const snapshot=doc.exists?JSON.parse(doc.data().snapshot):null;
      const policy=InMemoryPolicy.restoreSnapshot(snapshot,this.#options);
      const result=fn(policy);
      const encoded=JSON.stringify(policy.exportSnapshot());
      if(Buffer.byteLength(encoded,'utf8')>512*1024)throw new Error('Demo ledger capacity exceeded');
      tx.set(this.#ref,{snapshot:encoded,schema:1});
      return result;
    });
  }
  // Test fixture seeding only. Not exposed through a handler.
  seedVerifiedUserForTest(uid,record) { return this.#transaction(p=>p.putVerifiedUser(uid,record)); }
  reserve(uid,request) { return this.#transaction(p=>p.reserve(uid,request)); }
  async settle(uid,id,result) {
    // Trial activation requires a durably stored and validated plan; deliberately
    // unsupported at this adapter boundary until the FP-07 plan contract is ready.
    if (result?.planValidated || result?.planId) throw new Error('Trial plan persistence not integrated');
    return this.#transaction(p=>p.settle(uid,id,result));
  }
  readStateForTest(uid) {return this.#transaction(p=>p.getVerifiedState(uid));}
}
