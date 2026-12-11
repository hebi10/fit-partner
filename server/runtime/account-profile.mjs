import {validateProfile} from '../core/profile-contract.mjs';
import {ownerKey,exact,validInt,fail} from './runtime-contract.mjs';

/** Authenticated profile writer. No request can create a trial, subscription or administrator role. */
export class RuntimeAccountProfile{
  #db;#clock;
  constructor(db,{clock=()=>Date.now()}={}){
    if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function')throw Error('Firestore required');
    this.#db=db;this.#clock=clock;
  }
  async save(uid,body){
    if(!exact(body,['profile','expectedRevision'])||!validInt(body.expectedRevision))fail(400,'invalid_profile_request');
    const profile=validateProfile(body.profile),owner=ownerKey(uid);
    const accountRef=this.#db.doc('runtimeAccounts/'+owner),profileRef=this.#db.doc('runtimeProfiles/'+owner);
    return this.#db.runTransaction(async tx=>{
      const [a,p]=await Promise.all([tx.get(accountRef),tx.get(profileRef)]);
      const account=a.exists?a.data():null,prior=p.exists?p.data():null;
      if(account&&(account.ownerKey!==owner||account.active!==true))fail(403,'account_required');
      if(prior&&(prior.ownerKey!==owner||!validInt(prior.revision,1)))fail(503,'profile_integrity_error');
      if((prior?.revision??0)!==body.expectedRevision)fail(409,'profile_revision_conflict');
      const revision=body.expectedRevision+1,accountRevision=(account?.revision??0)+1;
      if(!validInt(revision,1)||!validInt(accountRevision,1))fail(503,'account_integrity_error');
      const consent={adultConfirmed:profile.adultConfirmed,termsAccepted:profile.termsAccepted,privacyAccepted:profile.privacyAccepted,
        healthDataAccepted:profile.healthDataAccepted,externalAiAccepted:profile.externalAiAccepted,consentVersion:profile.consentVersion};
      // Replace profile rather than merge on consent withdrawal; preserve billing/trial metadata exactly.
      tx.set(profileRef,{ownerKey:owner,revision,profile,updatedAt:this.#clock()});
      const revokePhoto=account?.healthDataAccepted===true&&!profile.healthDataAccepted;
      tx.set(accountRef,{...(account??{ownerKey:owner,active:true,everPurchased:false}),...consent,
        ...(revokePhoto?{photoConsent:false,photoEpoch:(account.photoEpoch??0)+1,recordSyncConsent:false,challengeConsent:false,challengeEpoch:(account.challengeEpoch??0)+1}:{}),revision:accountRevision});
      return {revision,aiConsent:consent.healthDataAccepted&&consent.externalAiAccepted};
    });
  }
  async get(uid){
    const owner=ownerKey(uid),a=this.#db.doc('runtimeAccounts/'+owner),p=this.#db.doc('runtimeProfiles/'+owner);
    return this.#db.runTransaction(async tx=>{
      const [account,profile]=await Promise.all([tx.get(a),tx.get(p)]);
      if(!account.exists)return {revision:0,profile:null};
      if(account.data().active!==true||account.data().ownerKey!==owner)fail(403,'account_required');
      if(!profile.exists)return {revision:0,profile:null};
      const row=profile.data();if(row.ownerKey!==owner)fail(503,'profile_integrity_error');
      return {revision:row.revision,profile:validateProfile(row.profile)};
    });
  }
}
export function createProfileRuntimeHandler({verifyIdentity,profiles}){
  return async ({method,path,headers,body})=>{
    if(path!=='/v1/profile'||!['GET','POST'].includes(method))fail(404,'unknown_profile_route');
    const uid=await verifyIdentity(headers);
    return method==='GET'?profiles.get(uid):profiles.save(uid,body);
  };
}
