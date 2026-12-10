import {ownerKey,validInt,fail} from './runtime-contract.mjs';
import {classifyVerifiedPlay,resolveServiceAccess} from '../core/subscription-policy.mjs';

/** Minimal display projection. Never exposes token digests, raw UID, roles or billing snapshots.
 * The actual AI/billing operation still performs its own fresh checks and cost reservation.
 */
export function accountStatus(account,owner,{billing,features={},now}){
 if(!validInt(now,0,Number.MAX_SAFE_INTEGER))fail(503,'invalid_clock');
 const flags={profile:features.profile===true,reportSelection:features.reportSelection===true,
   billingRefresh:features.billingRefresh===true,privateMedia:features.privateMedia===true,
   mediaPublication:features.privateMedia===true&&features.mediaPublication===true,
   mealPhoto:features.privateMedia===true&&features.mealPhoto===true};
 if(!account)return {registered:false,accountRevision:0,photoConsent:false,communityConsent:false,aiConsent:false,
   serviceState:'profile_required',expiresAt:null,serverNow:now,features:flags};
 if(account.ownerKey!==owner||account.active!==true||!validInt(account.revision,1))fail(403,'account_required');
 const aiConsent=account.adultConfirmed===true&&account.termsAccepted===true&&account.privacyAccepted===true&&account.healthDataAccepted===true&&account.externalAiAccepted===true&&account.consentVersion==='v1';
 let paid;
 if(account.paid||account.everPurchased===true){
  paid={state:'verification_required',aiAllowed:false};
  if(account.billingInvalidated!==true&&account.paid&&billing){
   try{paid=classifyVerifiedPlay(account.paid,{...billing,accountDigest:owner},now)}catch{}
  }
 }
 const service=resolveServiceAccess({accountActive:true,adult:account.adultConfirmed===true,aiConsent,trial:account.trial,paid,now});
 return {registered:true,accountRevision:account.revision,photoConsent:account.healthDataAccepted===true&&account.photoConsent===true,
  communityConsent:account.communityConsent===true,aiConsent,serviceState:service.state,expiresAt:service.expiresAt??null,serverNow:now,features:flags};
}
export async function readRuntimeAccountStatus(db,uid,options){
 const owner=ownerKey(uid),s=await db.doc('runtimeAccounts/'+owner).get();
 return accountStatus(s.exists?s.data():null,owner,options);
}
