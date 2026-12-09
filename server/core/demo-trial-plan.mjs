import {createHash} from 'node:crypto';
import {InMemoryPolicy, PolicyError, digest} from './policy.mjs';
import {assertDemoEnvironment} from './firebase-demo-ledger.mjs';
import {validateProfile} from './profile-contract.mjs';
import {previewFromCanonicalCatalog} from './catalog-plan-preview.mjs';

const hash=x=>createHash('sha256').update(x).digest('hex');
const reject=(status,code)=>{throw new PolicyError(status,code);};
const ownerKey=uid=>hash(uid);
const fixtureId=uid=>typeof uid==='string'&&/^fixture-[a-zA-Z0-9_-]{1,100}$/.test(uid);

/**
 * Emulator-only atomic trial transaction. No external provider, no real entitlement,
 * no client endpoint. The caller supplies a verified synthetic UID.
 * Production must reserve before external generation and finalize after durable validation.
 */
export class DemoTrialPlanService {
  #db; #options; #generate;
  constructor(db,{env=process.env,clock=()=>Date.now(),globalMonthlyBudgetMilliKrw,fixtureGenerator}={}){
    assertDemoEnvironment(env);
    if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw Error('Firestore adapter required');
    if(fixtureGenerator!==undefined&&typeof fixtureGenerator!=='function')throw Error('Invalid synthetic generator');
    this.#db=db;this.#options={clock,globalMonthlyBudgetMilliKrw};
    // Injected only by emulator tests; ordinary path uses actual catalog release gate.
    this.#generate=fixtureGenerator??previewFromCanonicalCatalog;
    new InMemoryPolicy(this.#options);
  }

  async start(uid,requestKey,input){
    if(!fixtureId(uid))reject(401,'fixture_identity_required');
    if(typeof requestKey!=='string'||!/^[a-zA-Z0-9_-]{12,80}$/.test(requestKey))reject(400,'invalid_request_key');
    if(!input||typeof input!=='object'||Array.isArray(input)||Object.keys(input).sort().join(',')!=='activeSymptoms,expectedProfileRevision,startDate,trialConsent,visitOffsets')reject(400,'unexpected_trial_field');
    if(input.trialConsent!==true)reject(403,'explicit_trial_consent_required');
    if(input.activeSymptoms!==false)reject(409,'safety_check_required');
    if(!Number.isSafeInteger(input.expectedProfileRevision)||input.expectedProfileRevision<1)reject(400,'invalid_revision');
    if(typeof input.startDate!=='string'||!/^\d{4}-\d{2}-\d{2}$/.test(input.startDate)||!Array.isArray(input.visitOffsets)||
      ![3,4].includes(input.visitOffsets.length)||input.visitOffsets.some(x=>!Number.isInteger(x)||x<0||x>6)||new Set(input.visitOffsets).size!==input.visitOffsets.length)reject(400,'invalid_schedule');
    const owner=ownerKey(uid),key=hash(JSON.stringify([uid,requestKey]));
    const profileRef=this.#db.doc('internalProfiles/'+owner);
    const ledgerRef=this.#db.doc('internalLedger/demoPolicy');
    const planRef=this.#db.doc('internalTrialPlans/'+owner);
    const requestRef=this.#db.doc('internalTrialRequests/'+key);
    const schedule={startDate:input.startDate,visitOffsets:[...input.visitOffsets].sort((a,b)=>a-b),activeSymptoms:false};
    const fingerprint=digest(JSON.stringify([input.expectedProfileRevision,schedule,true]));
    return this.#db.runTransaction(async tx=>{
      const [p,l,plan,replay]=await Promise.all([tx.get(profileRef),tx.get(ledgerRef),tx.get(planRef),tx.get(requestRef)]);
      if(!p.exists||p.data().ownerKey!==owner||p.data().revision!==input.expectedProfileRevision)reject(409,'profile_revision_conflict');
      const profile=validateProfile(p.data().profile);
      if(!profile.healthDataAccepted||!profile.externalAiAccepted)reject(403,'ai_consent_required');
      if(schedule.visitOffsets.length!==profile.weeklyDays)reject(400,'invalid_visit_schedule');
      const policy=InMemoryPolicy.restoreSnapshot(l.exists?JSON.parse(l.data().snapshot):null,this.#options);
      const user=policy.getVerifiedState(uid);
      if(!user||!user.accountActive||!user.adult||!user.aiConsent||user.consentVersion!=='v1')reject(403,'consent_or_account_required');
      if(replay.exists){
        const row=replay.data();
        if(row.owner!==owner||row.fingerprint!==fingerprint||!plan.exists||
          plan.data().owner!==owner||plan.data().planId!==row.result.planId)reject(409,'idempotency_conflict');
        return {...row.result,replay:true};
      }
      if(plan.exists||user.state!=='trial_eligible'||user.trialEverUsed===true)reject(403,'trial_ineligible');
      // Explicit consent is established by the authenticated request, not a client entitlement.
      policy.putVerifiedUser(uid,{...user,trialConsent:true});
      const reservation=policy.reserve(uid,{operation:'plan',requestKey,contentDigest:fingerprint},{trialStart:true});
      if(reservation.replay)reject(409,'reservation_without_saved_plan');
      // Pure, deterministic local synthetic generation is safe in a retried transaction.
      // Never put an external API call inside this callback.
      const preview=this.#generate({profile,...schedule});
      if(preview?.previewOnly!==true||preview.source!=='synthetic'||typeof preview.plan?.planId!=='string')reject(422,'invalid_preview');
      const settlement=policy.settle(uid,reservation.id,{kind:'completed',actualMilliKrw:0,planValidated:true,planId:preview.plan.planId});
      if(settlement.trialActivated!==true)reject(409,'trial_activation_failed');
      const serialized=JSON.stringify(policy.exportSnapshot());
      if(Buffer.byteLength(serialized,'utf8')>512*1024||Buffer.byteLength(JSON.stringify(preview),'utf8')>128*1024)reject(503,'demo_storage_capacity');
      const result={demoOnly:true,planId:preview.plan.planId,trialExpiresAt: settlement.expiresAt,trialActivated:true};
      // All writes commit together or none do. No response grants a production entitlement.
      tx.set(planRef,{owner,planId:result.planId,preview,profileRevision:input.expectedProfileRevision});
      tx.set(ledgerRef,{snapshot:serialized,schema:1});
      tx.set(requestRef,{owner,fingerprint,result});
      return {...result,replay:false};
    });
  }
}
