import { PolicyError } from './policy.mjs';
const bad=code=>{throw new PolicyError(422,code);};
function exact(value,keys) {
  return value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).length===keys.length&&keys.every(k=>Object.hasOwn(value,k));
}
function integer(value,min,max){return Number.isInteger(value)&&value>=min&&value<=max;}
const isoDate=/^\d{4}-\d{2}-\d{2}$/;
function dayAt(start,n) {
  if(typeof start!=='string'||!isoDate.test(start))bad('invalid_start_date');
  const timestamp=Date.parse(start+'T00:00:00.000Z');
  if(!Number.isFinite(timestamp)||new Date(timestamp).toISOString().slice(0,10)!==start)bad('invalid_start_date');
  return new Date(timestamp+n*86400000).toISOString().slice(0,10);
}
// The trusted catalog adapter must already filter review status, symptoms, restrictions, equipment and difficulty.
// Missing, draft or unreviewed exercise metadata cannot be used to validate model output.
export function validatePlanResult(value,{startDate,weeklyDays,catalogReleaseReady,eligibleExercises}) {
  if(catalogReleaseReady!==true||!Array.isArray(eligibleExercises)||!eligibleExercises.length||
      eligibleExercises.some(e=>e.reviewed!==true||typeof e.id!=='string'||!Array.isArray(e.cueIds)))bad('reviewed_catalog_required');
  if(![3,4].includes(weeklyDays))bad('invalid_visit_days');
  const allowed=new Map(eligibleExercises.map(e=>[e.id,new Set(e.cueIds)]));
  if(allowed.size!==eligibleExercises.length)bad('duplicate_catalog_id');
  if(!exact(value,['schemaVersion','planId','days','warnings','rationale'])||value.schemaVersion!==1||
      typeof value.planId!=='string'||!/^[a-zA-Z0-9_-]{8,80}$/.test(value.planId)||
      !Array.isArray(value.days)||value.days.length!==7||
      !Array.isArray(value.warnings)||value.warnings.length>8||value.warnings.some(x=>typeof x!=='string'||x.length>200)||
      typeof value.rationale!=='string'||value.rationale.length>500)bad('invalid_plan_schema');
  let workouts=0;
  value.days.forEach((day,i)=>{
    if(!exact(day,['date','type','exercises'])||day.date!==dayAt(startDate,i)||!['workout','rest'].includes(day.type)||!Array.isArray(day.exercises))bad('invalid_day');
    if(day.type==='rest'){if(day.exercises.length)bad('rest_day_exercises');return;}
    workouts++;
    if(day.exercises.length<1||day.exercises.length>8)bad('invalid_exercise_count');
    const seen=new Set();
    for(const e of day.exercises){
      if(!exact(e,['exerciseId','sets','repRange','restSec','cueIds','targetRpe'])||!allowed.has(e.exerciseId)||seen.has(e.exerciseId))bad('invalid_exercise_id');
      seen.add(e.exerciseId);
      // Conservative schema bounds, not an individualized exercise prescription.
      if(!integer(e.sets,1,4)||!Array.isArray(e.repRange)||e.repRange.length!==2||!integer(e.repRange[0],1,20)||!integer(e.repRange[1],e.repRange[0],20)||
        !integer(e.restSec,30,300)||!integer(e.targetRpe,1,8)||!Array.isArray(e.cueIds)||e.cueIds.length>5||
        new Set(e.cueIds).size!==e.cueIds.length||e.cueIds.some(id=>!allowed.get(e.exerciseId).has(id)))bad('invalid_exercise_limits');
    }
  });
  if(workouts!==weeklyDays)bad('invalid_workout_day_count');
  // Output remains untrusted text until the separate semantic safety gate approves it.
  return structuredClone(value);
}
// Only structured stops or referrals are accepted when a risk is present/unknown.
export function validateCoachResult(value,{activeSymptoms,semanticReview}) {
  if(!exact(value,['safetyStatus','message'])||!['normal','stop','refer'].includes(value.safetyStatus)||
      typeof value.message!=='string'||!value.message.trim()||value.message.length>500)bad('invalid_coach_schema');
  if(activeSymptoms!==false&&value.safetyStatus==='normal')bad('unsafe_continuation');
  if(semanticReview!=='approved')bad('semantic_review_required');
  return structuredClone(value);
}
