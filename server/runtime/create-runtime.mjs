import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {createPlaySubscriptionReader} from '../core/play-subscription-reader.mjs';
import {createOpenAiReportProvider} from './openai-report.mjs';
import {RuntimeReportLedger,createReportAiHandler} from './report-ledger.mjs';
import {RuntimeBillingSync,createBillingRefreshHandler} from './billing-sync.mjs';
import {RuntimeAccountProfile,createProfileRuntimeHandler} from './account-profile.mjs';
import {fail} from './runtime-contract.mjs';
import {RuntimeRateLimiter} from './rate-limit.mjs';

/** Server composition root. Does NOT initialize Firebase, listen on a port or enable paid operations.
 * Hosting bootstrap must provide real project-bound Admin SDK handles, Secret Manager/ADC,
 * HTTPS, per-route rate limiting and explicit operator configuration.
 */
export function createRuntime({auth,appCheck,db,allowedAppIds,features={},pricing,billing,secrets,play,clock=()=>Date.now()}={}){
  const verifyIdentity=createFirebaseIdentityVerifier({auth,appCheck,allowedAppIds});
  const limiter=new RuntimeRateLimiter(db,{clock});
  const gated=scope=>async headers=>{
    const uid=await verifyIdentity(headers);
    await limiter.check(uid,scope);
    return uid;
  };
  const profile=features.profile===true?createProfileRuntimeHandler({verifyIdentity:gated('profile'),profiles:new RuntimeAccountProfile(db,{clock})}):null;
  let report=null,billingRefresh=null;
  if(features.reportSelection===true){
    report=createReportAiHandler({enabled:true,verifyIdentity:gated('report'),ledger:new RuntimeReportLedger(db,{pricing,billing,clock}),
      provider:createOpenAiReportProvider({enabled:true,pricing,getApiKey:secrets?.readOpenAiKey})});
  }
  if(features.billingRefresh===true){
    const reader=createPlaySubscriptionReader({getAccessToken:play?.getAccessToken,getRevocationStatus:play?.getRevocationStatus,clock});
    billingRefresh=createBillingRefreshHandler({verifyIdentity:gated('billing'),sync:new RuntimeBillingSync(db,{enabled:true,reader,billing,clock})});
  }
  return async request=>{
    if(request?.path==='/v1/profile'){
      if(!profile)fail(503,'profile_runtime_disabled');
      return profile(request);
    }
    if(request?.path==='/v1/ai/report-selection'){
      if(!report)fail(503,'ai_provider_disabled');
      return report(request);
    }
    if(request?.path==='/v1/billing/refresh'){
      if(!billingRefresh)fail(503,'billing_sync_disabled');
      return billingRefresh(request);
    }
    fail(404,'unknown_route');
  };
}
