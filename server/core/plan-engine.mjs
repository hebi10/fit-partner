import { createHash } from 'node:crypto';
import { PolicyError } from './policy.mjs';
import { validateProfile, minimalPlanInput } from './profile-contract.mjs';
import { validatePlanResult } from './plan-contract.mjs';

const fail=(status,code)=>{throw new PolicyError(status,code);};
const levels=['beginner','intermediate','advanced'];
const validId=/^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const strength=new Set(['horizontal_push','vertical_push','chest_fly','vertical_pull','horizontal_pull','squat','lunge','hinge','hip_extension','knee_extension','knee_flexion','calf_raise','elbow_flexion','elbow_extension','shoulder_abduction','rear_delt']);
const day=(start,i)=>{
  if(typeof start!=='string'||!/^\d{4}-\d{2}-\d{2}$/.test(start))fail(400,'invalid_start_date');
  const n=Date.parse(start+'T00:00:00Z');
  if(!Number.isFinite(n)||new Date(n).toISOString().slice(0,10)!==start)fail(400,'invalid_start_date');
  return new Date(n+i*86400000).toISOString().slice(0,10);
};

// Only server-side callers may supply the verified profile, catalog and safety state.
// CatalogAdapter must use the canonical FP-06 validator and eligibility predicate.
// No request-body catalog, UID, entitlement, price, prompt or exercise review override.
export function preparePlanPreview({profile, catalog, catalogAdapter, startDate, visitOffsets, activeSymptoms}) {
  const p=validateProfile(profile);
  if(!p.healthDataAccepted||!p.externalAiAccepted)fail(403,'ai_consent_required');
  if(activeSymptoms!==false)fail(409,'safety_check_required');
  day(startDate,0);day(startDate,6);
  if(!Array.isArray(visitOffsets)||visitOffsets.length!==p.weeklyDays||
      visitOffsets.some(n=>!Number.isInteger(n)||n<0||n>6)||new Set(visitOffsets).size!==visitOffsets.length)
    fail(400,'invalid_visit_schedule');
  if(!catalog||catalog.releaseReady!==true||typeof catalog.catalogVersion!=='string'||
      !catalog.catalogVersion||!Array.isArray(catalog.exercises)||!catalog.exercises.length||
      catalog.exercises.some(e=>e.reviewStatus!=='approved'||!e.reviewer||!e.reviewedAt))
    fail(409,'reviewed_catalog_required');
  if(typeof catalogAdapter?.validate!=='function'||typeof catalogAdapter?.eligible!=='function')
    fail(503,'catalog_adapter_required');
  try { if(catalogAdapter.validate(catalog)!==true)fail(409,'invalid_catalog'); }
  catch { fail(409,'invalid_catalog'); }
  const ids=new Set(catalog.exercises.map(e=>e.id));
  if(ids.size!==catalog.exercises.length)fail(409,'invalid_catalog');
  const context={availableEquipment:p.equipmentIds,experience:p.experience,restrictions:p.restrictions,activeSymptoms:false};
  const exercises=catalog.exercises.filter(e=>{
    // Recheck critical filters at the plan boundary. Time-based exercise schemas are separate.
    return typeof e.id==='string'&&validId.test(e.id)&&strength.has(e.movement)&&
      levels.includes(e.difficulty)&&levels.indexOf(e.difficulty)<=levels.indexOf(p.experience)&&
      Array.isArray(e.equipment)&&e.equipment.every(x=>p.equipmentIds.includes(x))&&
      Array.isArray(e.restrictionTags)&&e.restrictionTags.every(x=>!p.restrictions.includes(x))&&
      Array.isArray(e.cues)&&e.cues.length>0&&catalogAdapter.eligible(catalog,e.id,context)===true;
  }).map(e=>({id:e.id,movement:e.movement,reviewed:true,cueIds:e.cues.map((_,i)=>e.id+':cue:'+(i+1))}))
    .sort((a,b)=>a.id.localeCompare(b.id,'en'));
  // Preview strength routines need distinct pushing, pulling and lower-body choices.
  const groups=[
    exercises.filter(e=>['horizontal_push','vertical_push'].includes(e.movement)),
    exercises.filter(e=>['horizontal_pull','vertical_pull'].includes(e.movement)),
    exercises.filter(e=>['squat','lunge','hinge','hip_extension'].includes(e.movement))
  ];
  if(groups.some(g=>!g.length))fail(409,'insufficient_eligible_exercises');
  const visits=[...visitOffsets].sort((a,b)=>a-b);
  // Only structured, minimized metadata; no measurements, identity or health restriction text.
  return {previewOnly:true,catalogVersion:catalog.catalogVersion,startDate,visits,weeklyDays:p.weeklyDays,
    input:minimalPlanInput(p,exercises.map(e=>e.id)),exercises,groups};
}

// Deterministic test provider. Not an OpenAI call, personalized prescription or release authorization.
export function generateSyntheticCandidate(prepared) {
  if(prepared?.previewOnly!==true)fail(400,'preview_context_required');
  const id='preview-'+createHash('sha256').update(JSON.stringify([prepared.catalogVersion,prepared.startDate,prepared.visits,prepared.input])).digest('hex').slice(0,20);
  let workout=0;
  const days=Array.from({length:7},(_,i)=>{
    const date=day(prepared.startDate,i);
    if(!prepared.visits.includes(i))return {date,type:'rest',exercises:[]};
    const chosen=prepared.groups.map(group=>group[workout%group.length]);workout++;
    return {date,type:'workout',exercises:chosen.map(e=>({
      exerciseId:e.id,sets:2,repRange:[8,10],restSec:90,cueIds:e.cueIds.slice(0,1),targetRpe:5
    }))};
  });
  return {schemaVersion:1,planId:id,days,warnings:[],rationale:'Synthetic development fixture only'};
}

export function validatePreviewCandidate(prepared,candidate) {
  if(prepared?.previewOnly!==true)fail(400,'preview_context_required');
  const validated=validatePlanResult(candidate,{startDate:prepared.startDate,weeklyDays:prepared.weeklyDays,catalogReleaseReady:true,eligibleExercises:prepared.exercises});
  const actual=validated.days.flatMap((d,i)=>d.type==='workout'?[i]:[]);
  if(JSON.stringify(actual)!==JSON.stringify(prepared.visits))fail(422,'visit_schedule_mismatch');
  // Prevent uncontrolled model text, automatic load increase or excessive preview workload.
  if(validated.rationale!=='Synthetic development fixture only'||validated.warnings.length)fail(422,'unreviewed_output_text');
  for(const d of validated.days) {
    if(d.exercises.length>3||d.exercises.some(e=>e.sets>2||e.targetRpe>5))fail(422,'preview_load_limit');
  }
  return {previewOnly:true,source:'synthetic',catalogVersion:prepared.catalogVersion,plan:validated};
}
export function createPlanPreview(input) {
  const prepared=preparePlanPreview(input);
  return validatePreviewCandidate(prepared,generateSyntheticCandidate(prepared));
}
