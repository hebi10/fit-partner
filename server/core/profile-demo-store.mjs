import { createHash } from 'node:crypto';
import { PolicyError } from './policy.mjs';
import { validateProfile } from './profile-contract.mjs';
import { assertDemoEnvironment } from './firebase-demo-ledger.mjs';

function ownerKey(uid) {
  if(typeof uid!=='string'||!uid||uid.length>128)throw new PolicyError(401,'unauthenticated');
  return createHash('sha256').update(uid).digest('hex');
}
// Demo-only durable store. Client SDK rules deny this entire path.
// No production auth state or trial eligibility may be granted by profile writes.
export class DemoProfileStore {
  #db;#clock;
  constructor(db,{env=process.env,clock=()=>Date.now()}={}) {
    assertDemoEnvironment(env);
    if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw new Error('Firestore adapter required');
    this.#db=db;this.#clock=clock;
  }
  async save(uid,profile,expectedRevision) {
    const key=ownerKey(uid),value=validateProfile(profile);
    if(!Number.isSafeInteger(expectedRevision)||expectedRevision<0)throw new PolicyError(400,'invalid_revision');
    const ref=this.#db.doc('internalProfiles/'+key);
    return this.#db.runTransaction(async tx=>{
      const doc=await tx.get(ref),previous=doc.exists?doc.data():null;
      if((previous?.revision??0)!==expectedRevision)throw new PolicyError(409,'profile_revision_conflict');
      const revision=expectedRevision+1;
      // An explicit consent withdrawal replaces (rather than merges) all previous sensitive fields.
      tx.set(ref,{ownerKey:key,profile:value,revision,updatedAt:this.#clock()});
      return {revision,consentVersion:value.consentVersion,aiConsent:value.healthDataAccepted&&value.externalAiAccepted};
    });
  }
  async get(uid) {
    const ref=this.#db.doc('internalProfiles/'+ownerKey(uid));
    const doc=await ref.get();
    if(!doc.exists)return {revision:0,profile:null};
    const value=doc.data();
    return {revision:value.revision,profile:validateProfile(value.profile)};
  }
}
export function createProfileHandler({verifyIdentity,store}) {
  return async function handle({method,path,headers,body}) {
    if(path!=='/v1/profile'||!['GET','POST'].includes(method))throw new PolicyError(404,'unknown_profile_route');
    const uid=await verifyIdentity(headers);
    if(method==='GET')return store.get(uid);
    if(!body||Array.isArray(body)||typeof body!=='object'||Object.keys(body).some(k=>!['profile','expectedRevision'].includes(k)))throw new PolicyError(400,'unexpected_body_field');
    return store.save(uid,body.profile,body.expectedRevision);
  };
}
