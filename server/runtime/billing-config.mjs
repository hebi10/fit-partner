import {ownerKey,validateBillingConfig,fail} from './runtime-contract.mjs';
import {readRuntimeAccountStatus} from './account-status.mjs';

export async function billingConfigFor(db,uid,{billing,features,now}){
 const config=validateBillingConfig(billing);
 const status=await readRuntimeAccountStatus(db,uid,{billing:config,features,now});
 if(!status.registered)fail(403,'account_required');
 // Own trial never triggers a paid purchase automatically, and active subscriptions must be restored/managed.
 const purchaseAllowed=features.billingPurchase===true&&status.aiConsent&&
  ['trial_expired','expired','revoked','pending_canceled'].includes(status.serviceState);
 return {...config,accountDigest:ownerKey(uid),purchaseAllowed};
}
