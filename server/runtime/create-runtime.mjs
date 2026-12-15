import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {createPlaySubscriptionReader} from '../core/play-subscription-reader.mjs';
import {createOpenAiReportProvider} from './openai-report.mjs';
import {RuntimeReportLedger,createReportAiHandler} from './report-ledger.mjs';
import {RuntimeBillingSync,createBillingRefreshHandler} from './billing-sync.mjs';
import {createPlayAcknowledgement} from './play-acknowledgement.mjs';
import {billingConfigFor} from './billing-config.mjs';
import {RuntimeAccountProfile,createProfileRuntimeHandler} from './account-profile.mjs';
import {fail} from './runtime-contract.mjs';
import {RuntimeRateLimiter} from './rate-limit.mjs';
import {RuntimeRecordSync} from './record-sync.mjs';
import {RuntimeWorkoutAttendance} from './workout-attendance.mjs';
import {RuntimePrivateMedia,createPrivateObjectStore} from './private-media.mjs';
import {RuntimeMediaPublication} from './media-publication.mjs';
import {RuntimeMealPhotoLedger,createMealPhotoHandler} from './meal-photo-ledger.mjs';
import {createOpenAiMealPhotoProvider} from './openai-meal-photo.mjs';
import {exact} from './runtime-contract.mjs';
import {readRuntimeAccountStatus} from './account-status.mjs';
import {RuntimePlanLedger,createPlanHandler} from './plan-ledger.mjs';
import {createOpenAiPlanProvider} from './openai-plan.mjs';
import {RuntimeMealTextLedger,createMealTextHandler} from './meal-text-ledger.mjs';
import {createOpenAiMealTextProvider} from './openai-meal-text.mjs';

/** Server composition root. Does NOT initialize Firebase, listen on a port or enable paid operations.
 * Hosting bootstrap must provide real project-bound Admin SDK handles, Secret Manager/ADC,
 * HTTPS, per-route rate limiting and explicit operator configuration.
 */
export function createRuntime({auth,appCheck,db,allowedAppIds,features={},pricing,billing,secrets,play,media,mealPhotoPricing,planPricing,mealTextPricing,recordSync,clock=()=>Date.now()}={}){
  const verifyIdentity=createFirebaseIdentityVerifier({auth,appCheck,allowedAppIds});
  const limiter=new RuntimeRateLimiter(db,{clock});
  const gated=scope=>async headers=>{
    const uid=await verifyIdentity(headers);
    await limiter.check(uid,scope);
    return uid;
  };
  const verifyRecent=createFirebaseIdentityVerifier({auth,appCheck,allowedAppIds,recentAuthMs:5*60*1000,clock});
  const profile=features.profile===true?createProfileRuntimeHandler({verifyIdentity:gated('profile'),profiles:new RuntimeAccountProfile(db,{clock})}):null;
  if(features.recordSync===true&&!profile)fail(503,'profile_runtime_disabled');
  const records=features.recordSync===true?new RuntimeRecordSync(db,{...recordSync,clock}):null;
  if(features.recordSyncV2===true&&!records)fail(503,'record_backup_disabled');
  if(features.privacyExport===true&&(!records||!profile))fail(503,'privacy_export_dependencies_required');
  const exportProfile=features.privacyExport===true?new RuntimeAccountProfile(db,{clock}):null;
  let report=null,billingRefresh=null,plan=null,mealText=null;
  if(features.mealText===true){
    if(!profile)fail(503,'profile_runtime_disabled');
    if((features.reportSelection===true&&pricing?.globalMonthlyBudgetMilliKrw!==mealTextPricing?.globalMonthlyBudgetMilliKrw)||
       (features.planGeneration===true&&planPricing?.globalMonthlyBudgetMilliKrw!==mealTextPricing?.globalMonthlyBudgetMilliKrw)||
       (features.mealPhoto===true&&mealPhotoPricing?.globalMonthlyBudgetMilliKrw!==mealTextPricing?.globalMonthlyBudgetMilliKrw))fail(503,'shared_ai_budget_required');
    mealText=createMealTextHandler({verifyIdentity:gated('mealText'),ledger:new RuntimeMealTextLedger(db,{pricing:mealTextPricing,billing,clock}),
      provider:createOpenAiMealTextProvider({enabled:true,pricing:mealTextPricing,getApiKey:secrets?.readOpenAiKey})});
  }
  if(features.planGeneration===true){
    if(!profile)fail(503,'profile_runtime_disabled');
    if((features.reportSelection===true&&pricing?.globalMonthlyBudgetMilliKrw!==planPricing?.globalMonthlyBudgetMilliKrw)||
       (features.mealPhoto===true&&mealPhotoPricing?.globalMonthlyBudgetMilliKrw!==planPricing?.globalMonthlyBudgetMilliKrw))fail(503,'shared_ai_budget_required');
    plan=createPlanHandler({verifyIdentity:gated('plan'),ledger:new RuntimePlanLedger(db,{pricing:planPricing,billing,clock}),
      provider:createOpenAiPlanProvider({enabled:true,pricing:planPricing,getApiKey:secrets?.readOpenAiKey})});
  }
  if(features.reportSelection===true){
    report=createReportAiHandler({enabled:true,verifyIdentity:gated('report'),ledger:new RuntimeReportLedger(db,{pricing,billing,clock}),
      provider:createOpenAiReportProvider({enabled:true,pricing,getApiKey:secrets?.readOpenAiKey})});
  }
  if(features.billingPurchase===true&&(!profile||features.billingRefresh!==true))fail(503,'billing_purchase_config_required');
  if(features.billingRefresh===true){
    const reader=createPlaySubscriptionReader({getAccessToken:play?.getAccessToken,getRevocationStatus:play?.getRevocationStatus,clock});
    const acknowledge=features.billingPurchase===true?createPlayAcknowledgement({enabled:true,getAccessToken:play?.getAccessToken,clock}):null;
    billingRefresh=createBillingRefreshHandler({verifyIdentity:gated('billing'),sync:new RuntimeBillingSync(db,{enabled:true,reader,billing,acknowledge,clock})});
  }
  if(features.workoutChallenge===true&&(!profile||!plan||features.mediaPublication!==true||features.privateMedia!==true))fail(503,'challenge_dependencies_required');
  const attendance=features.workoutChallenge===true?new RuntimeWorkoutAttendance(db,{clock}):null;
  let privateMedia=null,publication=null,meal=null;
  if(features.privateMedia===true){
    const objects=createPrivateObjectStore(media?.bucket);
    privateMedia=new RuntimePrivateMedia(db,{objects,clock});
    if(features.mediaPublication===true)publication=new RuntimeMediaPublication(db,{objects,clock,verifyModerator:media?.verifyModerator,attendanceEnabled:attendance!==null});
    if(features.mealPhoto===true){
      if(pricing?.globalMonthlyBudgetMilliKrw!==mealPhotoPricing?.globalMonthlyBudgetMilliKrw)fail(503,'shared_ai_budget_required');
      meal=createMealPhotoHandler({verifyIdentity:gated('mealPhoto'),ledger:new RuntimeMealPhotoLedger(db,{pricing:mealPhotoPricing,billing,clock}),
        objects,provider:createOpenAiMealPhotoProvider({enabled:true,pricing:mealPhotoPricing,getApiKey:secrets?.readOpenAiKey})});
    }
  }else if(features.mediaPublication===true||features.mealPhoto===true)fail(503,'private_media_required');
  return async request=>{
    if(request?.path?.startsWith('/v1/privacy/export/')){
      if(!exportProfile)fail(503,'privacy_export_disabled');
      if(request.method!=='POST')fail(404,'unknown_route');
      const uid=await verifyRecent(request.headers);
      await limiter.check(uid,'privacyExport');
      const b=request.body;
      switch(request.path){
        case '/v1/privacy/export/profile':
          if(!exact(b,[]))fail(400,'invalid_export_request');
          return {schema:1,scope:'server-profile',...await exportProfile.get(uid)};
        case '/v1/privacy/export/records/manifest':
          if(!exact(b,[]))fail(400,'invalid_export_request');
          return {schema:1,scope:'server-record-backup',...await records.exportManifest(uid)};
        case '/v1/privacy/export/records/page':
          return {schema:1,scope:'server-record-backup',...await records.exportPage(uid,b)};
        default:fail(404,'unknown_route');
      }
    }
    if(request?.path==='/v1/account/status'){
      if(!profile)fail(503,'profile_runtime_disabled');
      if(request.method!=='GET')fail(404,'unknown_route');
      return readRuntimeAccountStatus(db,await gated('profile')(request.headers),{billing,features,now:clock()});
    }
    if(request?.path==='/v1/ai/plan'||request?.path==='/v1/plans/current'){
      if(!plan)fail(503,'plan_runtime_disabled');return plan(request);
    }
    if(request?.path==='/v1/ai/meal-text'){
      if(!mealText)fail(503,'meal_text_disabled');return mealText(request);
    }
    if(request?.path==='/v1/ai/meal-photo'){
      if(!meal)fail(503,'photo_ai_disabled');return meal(request);
    }
    if(request?.path?.startsWith('/v1/challenge/')){
      if(!attendance)fail(503,'challenge_disabled');
      if(request.method!=='POST')fail(404,'unknown_route');
      const uid=await gated('challenge')(request.headers),b=request.body;
      switch(request.path){
       case '/v1/challenge/week':if(!exact(b,[]))fail(400,'invalid_challenge_request');return attendance.week(uid);
       case '/v1/challenge/consent':return attendance.consent(uid,b);
       case '/v1/challenge/start':return attendance.start(uid,b);
       case '/v1/challenge/event':return attendance.advance(uid,b);
       default:fail(404,'unknown_route');
      }
    }
    if(request?.path?.startsWith('/v1/records/')){
      if(!records)fail(503,'record_backup_disabled');
      if(request.method!=='POST')fail(404,'unknown_route');
      const bulk=request.path.startsWith('/v1/records/v2/');
      if(bulk&&features.recordSyncV2!==true)fail(503,'record_backup_v2_disabled');
      const uid=await gated(bulk?'recordsBulk':'records')(request.headers),b=request.body;
      switch(request.path){
       case '/v1/records/status':if(!exact(b,[]))fail(400,'invalid_record_backup_request');return records.status(uid);
       case '/v1/records/consent':return records.consent(uid,b);
       case '/v1/records/read':if(!exact(b,[]))fail(400,'invalid_record_backup_request');return records.read(uid);
       case '/v1/records/write':return records.write(uid,b);
       case '/v1/records/erase':return records.erase(uid,b);
       case '/v1/records/v2/manifest':if(!exact(b,[]))fail(400,'invalid_record_backup_request');return records.manifest(uid);
       case '/v1/records/v2/page':return records.readPage(uid,b);
       case '/v1/records/v2/begin':return records.beginPatch(uid,b);
       case '/v1/records/v2/stage':return records.stagePatch(uid,b);
       case '/v1/records/v2/commit':return records.commitPatch(uid,b);
       case '/v1/records/v2/discard':return records.discardPatch(uid,b);
       default:fail(404,'unknown_route');
      }
    }
    if(request?.path?.startsWith('/v1/media/')){
      if(!privateMedia)fail(503,'private_media_disabled');
      if(request.method!=='POST')fail(404,'unknown_route');
      const uid=await gated('photo')(request.headers),b=request.body;
      switch(request.path){
       case '/v1/media/consent':return privateMedia.consent(uid,b);
       case '/v1/media/upload':return privateMedia.upload(uid,b);
       case '/v1/media/read':if(!exact(b,['photoId']))fail(400,'invalid_photo_request');return privateMedia.read(uid,b.photoId);
       case '/v1/media/remove':if(!exact(b,['photoId','expectedRevision']))fail(400,'invalid_photo_request');return privateMedia.remove(uid,b.photoId,b.expectedRevision);
       case '/v1/media/memo':return privateMedia.editMemo(uid,b);
       case '/v1/media/list':if(!exact(b,[]))fail(400,'invalid_photo_request');return privateMedia.list(uid);
       default:fail(404,'unknown_route');
      }
    }
    if(request?.path?.startsWith('/v1/community-media/')){
      if(!publication)fail(503,'media_publication_disabled');
      if(request.method!=='POST')fail(404,'unknown_route');
      const admin=['/v1/community-media/role','/v1/community-media/review','/v1/community-media/review-read','/v1/community-media/queue'].includes(request.path);
      const uid=await gated(admin?'moderator':'community')(request.headers),b=request.body;
      switch(request.path){
       case '/v1/community-media/consent':return publication.consent(uid,b);
       case '/v1/community-media/submit':return publication.submit(uid,b);
       case '/v1/community-media/submit-summary':if(!attendance)fail(503,'challenge_disabled');return publication.submitSummary(uid,b);
       case '/v1/community-media/review':return publication.review(uid,b);
       case '/v1/community-media/review-read':if(!exact(b,['postId']))fail(400,'invalid_post_request');return publication.reviewRead(uid,b.postId);
       case '/v1/community-media/read':if(!exact(b,['postId','includeImage'])||typeof b.includeImage!=='boolean')fail(400,'invalid_post_request');return publication.read(uid,b.postId,{includeImage:b.includeImage});
       case '/v1/community-media/feed':return publication.feed(uid,b);
       case '/v1/community-media/mine':return publication.mine(uid,b);
       case '/v1/community-media/react':return publication.react(uid,b);
       case '/v1/community-media/role':if(!exact(b,[]))fail(400,'invalid_role_request');return publication.role(uid);
       case '/v1/community-media/queue':return publication.queue(uid,b);
       case '/v1/community-media/withdraw':return publication.withdraw(uid,b);
       case '/v1/community-media/report':return publication.report(uid,b);
       case '/v1/community-media/block':return publication.block(uid,b);
       case '/v1/community-media/blocked':return publication.blocked(uid,b);
       case '/v1/community-media/unblock':return publication.unblock(uid,b);
       default:fail(404,'unknown_route');
      }
    }
    if(request?.path==='/v1/profile'){
      if(!profile)fail(503,'profile_runtime_disabled');
      return profile(request);
    }
    if(request?.path==='/v1/ai/local-report'&&!profile)fail(503,'profile_runtime_disabled');
    if(request?.path==='/v1/ai/report-selection'||request?.path==='/v1/ai/local-report'){
      if(!report)fail(503,'ai_provider_disabled');
      return report(request);
    }
    if(request?.path==='/v1/billing/config'){
      if(!profile||!billingRefresh)fail(503,'billing_sync_disabled');
      if(request.method!=='GET')fail(404,'unknown_route');
      return billingConfigFor(db,await gated('billing')(request.headers),{billing,features,now:clock()});
    }
    if(request?.path==='/v1/billing/refresh'){
      if(!billingRefresh)fail(503,'billing_sync_disabled');
      return billingRefresh(request);
    }
    fail(404,'unknown_route');
  };
}
