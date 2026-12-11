import {digest,ownerKey,validInt,exact,fail} from './runtime-contract.mjs';
import {validateProfile} from '../core/profile-contract.mjs';
import {prepareRuntimePlan,buildSelectedPlan} from './plan-selection.mjs';
const row=s=>s.exists?s.data():null;
const DAY=86400000,MAX_ATTEMPT_MS=4*60*60*1000;
// Server receipt timing is a bounded anti-replay/rapid-submission check, not exercise or posture measurement.
const MIN_REST_MS=80000,MIN_SET_MS=1000;
const date=v=>typeof v==='string'&&/^\d{4}-\d{2}-\d{2}$/.test(v)&&Number.isFinite(Date.parse(v+'T00:00:00Z'))&&new Date(Date.parse(v+'T00:00:00Z')).toISOString().slice(0,10)===v;
const id=v=>typeof v==='string'&&/^[A-Za-z0-9_-]{8,80}$/.test(v);
const hash=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v);
const events=new Set(['warmup','begin','finish','pause','complete','cancel']);
function localDay(now,zone){
 const p=Object.fromEntries(new Intl.DateTimeFormat('en-CA',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'}).formatToParts(new Date(now)).map(x=>[x.type,x.value]));
 return p.year+'-'+p.month+'-'+p.day;
}
export function challengeWeek(now){
 if(!validInt(now,0,Number.MAX_SAFE_INTEGER-DAY*14))fail(503,'invalid_clock');
 const today=localDay(now,'Asia/Seoul'),d=new Date(today+'T00:00:00Z');
 const monday=d.getTime()-((d.getUTCDay()+6)%7)*DAY;
 return {today,dates:Array.from({length:7},(_,i)=>new Date(monday+i*DAY).toISOString().slice(0,10))};
}
function ownerAccount(a,owner){
 if(!a||a.ownerKey!==owner||!validInt(a.revision,1))fail(404,'account_not_found');
}
function eligible(a,owner){
 ownerAccount(a,owner);
 if(a.active!==true||a.adultConfirmed!==true||a.termsAccepted!==true||a.privacyAccepted!==true||
    a.consentVersion!=='v1'||a.healthDataAccepted!==true||a.communityConsent!==true)fail(403,'challenge_consent_required');
}
function epoch(a){const e=a.challengeEpoch??0;if(!validInt(e))fail(503,'challenge_integrity');return e}
function allowed(a,owner){eligible(a,owner);if(a.challengeConsent!==true)fail(403,'challenge_consent_required')}
export const attendanceRef=(db,owner,day)=>db.doc('runtimeWorkoutAttendance/'+digest([owner,day]));
export function assertShareableAttendance(a,owner,receipt,day,expectedEpoch){
 allowed(a,owner);
 if(epoch(a)!==expectedEpoch||!receipt||receipt.owner!==owner||receipt.date!==day||receipt.credited!==true||
    receipt.creditEpoch!==expectedEpoch||receipt.sets!==6)fail(404,'attendance_not_found');
 return true;
}
export const attendanceSummary=()=> '운동 계획 완료 · 6세트 (사용자 입력 기반 앱 진행 기록)';
function attemptView(a){return {attemptId:a.id,revision:a.revision,state:a.state,completedSets:a.completedSets,date:a.date}}
function checkedAttempt(a,owner){
 if(!a||a.owner!==owner)fail(404,'challenge_attempt_not_found');
 if(!hash(a.id)||!date(a.date)||!id(a.planId)||!date(a.planDate)||!validInt(a.revision,1,200)||
    !validInt(a.completedSets,0,6)||!['warmup','ready','active','cooldown','complete','canceled'].includes(a.state)||
    !validInt(a.epoch)||!validInt(a.startedAt,0,Number.MAX_SAFE_INTEGER)||!validInt(a.lastAt,a.startedAt,Number.MAX_SAFE_INTEGER)||
    !validInt(a.nextBeginAt,0,Number.MAX_SAFE_INTEGER)||!validInt(a.expiresAt,a.startedAt,Number.MAX_SAFE_INTEGER))fail(503,'challenge_integrity');
 return a;
}
function terminal(a){return a.state==='complete'||a.state==='canceled'}
/** Current reviewed plan and immutable plan row must match the server-issued schedule. */
async function checkPlan(db,tx,owner,planId,planDate,now,prepare){
 const [p,pointer,stored]=await Promise.all([tx.get(db.doc('runtimeProfiles/'+owner)),tx.get(db.doc('runtimeActivePlans/'+owner)),
  tx.get(db.doc('runtimePlans/'+digest([owner,planId])))]);
 const profile=row(p),active=row(pointer),plan=row(stored);
 if(!profile||profile.ownerKey!==owner||!validInt(profile.revision,1)||!active||active.ownerKey!==owner||active.planId!==planId||
    !plan||plan.ownerKey!==owner||plan.planId!==planId||plan.profileRevision!==profile.revision)fail(409,'challenge_plan_changed');
 const v=validateProfile(profile.profile);
 if(localDay(now,v.timezone)!==planDate)fail(409,'challenge_day_changed');
 try{
  const days=plan.plan.days;
  if(!Array.isArray(days)||days.length!==7||plan.plan.planId!==planId)throw Error('invalid plan');
  const visits=days.flatMap((d,i)=>d.type==='workout'?[i]:[]);
  const prepared=prepare({profile:{...v,externalAiAccepted:true},startDate:days[0].date,visitOffsets:visits,activeSymptoms:false});
  if(prepared.catalogDigest!==plan.catalogDigest||prepared.catalogVersion!==plan.catalogVersion)throw Error('catalog changed');
  const selection={days:visits.map(i=>({offset:i,pushExerciseId:days[i].exercises[0].exerciseId,
    pullExerciseId:days[i].exercises[1].exerciseId,lowerExerciseId:days[i].exercises[2].exerciseId}))};
  if(digest(buildSelectedPlan(prepared,selection,planId))!==digest(plan.plan))throw Error('plan mismatch');
  if(days.filter(d=>d.date===planDate&&d.type==='workout').length!==1)throw Error('not a workout day');
 }catch{fail(409,'challenge_plan_review_required')}
 return {revision:profile.revision,weeklyDays:v.weeklyDays};
}
export class RuntimeWorkoutAttendance{
 #db;#clock;#prepare;
 constructor(db,{clock=()=>Date.now(),prepare=prepareRuntimePlan}={}){
  if(typeof db?.runTransaction!=='function'||typeof db?.doc!=='function'||typeof prepare!=='function')throw Error('Attendance dependencies required');
  this.#db=db;this.#clock=clock;this.#prepare=prepare;
 }
 #account(owner){return this.#db.doc('runtimeAccounts/'+owner)}
 #attempt(owner,sessionId){return this.#db.doc('runtimeWorkoutAttempts/'+digest([owner,sessionId]))}
 async consent(uid,input){
  if(!exact(input,['version','accepted','expectedRevision'])||input.version!=='v1'||typeof input.accepted!=='boolean'||!validInt(input.expectedRevision,1))
   fail(400,'invalid_challenge_consent');
  const owner=ownerKey(uid),ref=this.#account(owner);
  return this.#db.runTransaction(async tx=>{
   const a=row(await tx.get(ref));ownerAccount(a,owner);
   if(a.revision!==input.expectedRevision)fail(409,'account_revision_conflict');
   if(input.accepted)eligible(a,owner);
   const next={...a,challengeConsent:input.accepted,challengeEpoch:epoch(a)+(a.challengeConsent===input.accepted?0:1),revision:a.revision+1};
   if(!validInt(next.revision,1)||!validInt(next.challengeEpoch))fail(503,'challenge_integrity');
   tx.set(ref,next);return {consent:input.accepted,accountRevision:next.revision};
  });
 }
 async week(uid){
  const owner=ownerKey(uid),ref=this.#account(owner);
  return this.#db.runTransaction(async tx=>{
   const a=row(await tx.get(ref));ownerAccount(a,owner);
   const {today,dates}=challengeWeek(this.#clock());
   let consent=false;try{allowed(a,owner);consent=true}catch{}
   if(!consent)return {consent:false,accountRevision:a.revision,today,weekStart:dates[0],goal:null,days:dates.map(date=>({date,credited:false}))};
   const [profile,...receipts]=await Promise.all([tx.get(this.#db.doc('runtimeProfiles/'+owner)),...dates.map(d=>tx.get(attendanceRef(this.#db,owner,d)))]);
   const p=row(profile);if(!p||p.ownerKey!==owner)fail(503,'challenge_integrity');
   const goal=validateProfile(p.profile).weeklyDays;
   return {consent:true,accountRevision:a.revision,today,weekStart:dates[0],goal,days:dates.map((date,i)=>{
    const r=row(receipts[i]);
    return {date,credited:!!r&&date<=today&&r.owner===owner&&r.date===date&&r.credited===true&&r.creditEpoch===epoch(a)&&r.sets===6};
   })};
  });
 }
 async start(uid,input){
  if(!exact(input,['sessionId','planId','planDate','participationConfirmed'])||!id(input.sessionId)||!id(input.planId)||!date(input.planDate)||
     input.participationConfirmed!==true)fail(400,'invalid_challenge_start');
  const owner=ownerKey(uid),ref=this.#attempt(owner,input.sessionId);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),day=challengeWeek(now).today,dayRef=attendanceRef(this.#db,owner,day);
   const [a,old,d]=await Promise.all([tx.get(this.#account(owner)),tx.get(ref),tx.get(dayRef)]);
   const account=row(a);allowed(account,owner);
   const existing=row(old),daily=row(d);
   if(existing){
    const prior=checkedAttempt(existing,owner);
    if(prior.planId!==input.planId||prior.planDate!==input.planDate||prior.epoch!==epoch(account)||prior.date!==day||prior.expiresAt<=now)
     fail(409,'challenge_attempt_changed');
    return attemptView(prior);
   }
   if(daily&&(daily.owner!==owner||daily.date!==day||!validInt(daily.attemptCount,1,4)))fail(503,'challenge_integrity');
   if(daily?.credited===true)fail(409,'challenge_already_credited');
   if(daily?.attemptCount>=4)fail(429,'challenge_attempt_limit');
   if(daily?.activeAttempt){
    const prev=checkedAttempt(row(await tx.get(this.#db.doc('runtimeWorkoutAttempts/'+daily.activeAttempt))),owner);
    if(!terminal(prev)&&prev.expiresAt>now&&prev.epoch===epoch(account))fail(409,'challenge_attempt_active');
   }
   const plan=await checkPlan(this.#db,tx,owner,input.planId,input.planDate,now,this.#prepare);
   const attempt={id:ref.id,owner,date:day,planDate:input.planDate,planId:input.planId,profileRevision:plan.revision,epoch:epoch(account),
    state:'warmup',revision:1,completedSets:0,startedAt:now,lastAt:now,nextBeginAt:now,expiresAt:now+MAX_ATTEMPT_MS,lastEvent:null};
   tx.set(ref,attempt);tx.set(dayRef,{owner,date:day,attemptCount:(daily?.attemptCount??0)+1,activeAttempt:ref.id,credited:false});
   return attemptView(attempt);
  });
 }
 async advance(uid,input){
  if(!exact(input,['attemptId','expectedRevision','event'])||!hash(input.attemptId)||!validInt(input.expectedRevision,1,200)||!events.has(input.event))
   fail(400,'invalid_challenge_event');
  const owner=ownerKey(uid),ref=this.#db.doc('runtimeWorkoutAttempts/'+input.attemptId);
  return this.#db.runTransaction(async tx=>{
   const now=this.#clock(),today=challengeWeek(now).today;
   const [a,s]=await Promise.all([tx.get(this.#account(owner)),tx.get(ref)]);
   const account=row(a);allowed(account,owner);const old=checkedAttempt(row(s),owner);
   if(old.epoch!==epoch(account)||old.date!==today||old.expiresAt<=now||old.lastAt>now)fail(409,'challenge_attempt_changed');
   if(old.revision===input.expectedRevision+1&&old.lastEvent===input.event)return attemptView(old);
   if(terminal(old)||old.revision!==input.expectedRevision||old.revision>=200)fail(409,'challenge_event_conflict');
   const dayRef=attendanceRef(this.#db,owner,old.date),daily=row(await tx.get(dayRef));
   if(!daily||daily.owner!==owner||daily.date!==old.date||daily.activeAttempt!==old.id||daily.credited===true)fail(409,'challenge_attempt_changed');
   const next={...old,revision:old.revision+1,lastAt:now,lastEvent:input.event};
   if(input.event==='cancel')next.state='canceled';
   else{
    // A profile/active-plan change invalidates the attempt; server revalidates reviewed plan at completion.
    const [p,active]=await Promise.all([tx.get(this.#db.doc('runtimeProfiles/'+owner)),tx.get(this.#db.doc('runtimeActivePlans/'+owner))]);
    if(row(p)?.ownerKey!==owner||row(p)?.revision!==old.profileRevision||row(active)?.ownerKey!==owner||row(active)?.planId!==old.planId)
     fail(409,'challenge_plan_changed');
    switch(input.event){
     case 'warmup':if(old.state!=='warmup')fail(409,'challenge_event_order');next.state='ready';break;
     case 'begin':if(old.state!=='ready'||old.completedSets>=6||now<old.nextBeginAt)fail(409,'challenge_event_order');next.state='active';break;
     case 'finish':
      if(old.state!=='active'||now-old.lastAt<MIN_SET_MS)fail(409,'challenge_event_order');
      next.completedSets=old.completedSets+1;next.state=next.completedSets===6?'cooldown':'ready';next.nextBeginAt=now+MIN_REST_MS;break;
     case 'pause':if(old.state==='active')next.state='ready';break; // Never credit an interrupted set.
     case 'complete':
      if(old.state!=='cooldown'||old.completedSets!==6)fail(409,'challenge_event_order');
      const verified=await checkPlan(this.#db,tx,owner,old.planId,old.planDate,now,this.#prepare);
      if(verified.revision!==old.profileRevision)fail(409,'challenge_plan_changed');
      next.state='complete';
      tx.set(dayRef,{...daily,activeAttempt:null,credited:true,creditEpoch:old.epoch,sets:6,creditedAt:now});
      break;
    }
   }
   if(next.state==='canceled')tx.set(dayRef,{...daily,activeAttempt:null});
   tx.set(ref,next);return attemptView(next);
  });
 }
}
