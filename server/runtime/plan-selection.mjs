import {loadCatalog,validateCatalog,eligibleForPlan} from '../../catalog/catalog.mjs';
import {preparePlanPreview} from '../core/plan-engine.mjs';
import {validatePlanResult} from '../core/plan-contract.mjs';
import {digest,exact,fail} from './runtime-contract.mjs';

// Only the checked-in, reviewed canonical catalog is used by the runtime composition.
export function prepareRuntimePlan(input){
 const catalog=loadCatalog();
 return {...preparePlanPreview({...input,catalog,catalogAdapter:{validate:validateCatalog,eligible:eligibleForPlan}}),catalogDigest:digest(catalog)};
}

const keys=['offset','pushExerciseId','pullExerciseId','lowerExerciseId'];
export function selectionInput(prepared){
 if(prepared?.previewOnly!==true||!Array.isArray(prepared.groups)||prepared.groups.length!==3||
   !Array.isArray(prepared.visits)||![3,4].includes(prepared.visits.length))fail(422,'invalid_plan_context');
 const groups=prepared.groups.map(g=>g.map(e=>e.id));
 if(groups.some(g=>!g.length||g.length>200))fail(422,'invalid_plan_context');
 return {goal:prepared.input.goal,experience:prepared.input.experience,visitOffsets:[...prepared.visits],
   pushExerciseIds:groups[0],pullExerciseIds:groups[1],lowerExerciseIds:groups[2]};
}
export function validateSelection(prepared,value){
 const input=selectionInput(prepared);
 if(!exact(value,['days'])||!Array.isArray(value.days)||value.days.length!==input.visitOffsets.length)fail(422,'invalid_plan_selection');
 return {days:value.days.map((d,i)=>{
  if(!exact(d,keys)||d.offset!==input.visitOffsets[i]||!input.pushExerciseIds.includes(d.pushExerciseId)||
    !input.pullExerciseIds.includes(d.pullExerciseId)||!input.lowerExerciseIds.includes(d.lowerExerciseId)||
    new Set([d.pushExerciseId,d.pullExerciseId,d.lowerExerciseId]).size!==3)fail(422,'invalid_plan_selection');
  return Object.fromEntries(keys.map(k=>[k,d[k]]));
 })};
}
export function buildSelectedPlan(prepared,selection,planId){
 const result=validateSelection(prepared,selection),map=new Map(prepared.exercises.map(e=>[e.id,e]));
 const byOffset=new Map(result.days.map(d=>[d.offset,d]));
 const days=Array.from({length:7},(_,i)=>{
  const date=new Date(Date.parse(prepared.startDate+'T00:00:00Z')+i*86400000).toISOString().slice(0,10);
  const d=byOffset.get(i);
  if(!d)return {date,type:'rest',exercises:[]};
  return {date,type:'workout',exercises:[d.pushExerciseId,d.pullExerciseId,d.lowerExerciseId].map(id=>{
   const item=map.get(id);if(!item)fail(422,'invalid_exercise_id');
   // Model output never controls load, repetitions, safety text or coaching cues.
   return {exerciseId:id,sets:2,repRange:[8,10],restSec:90,cueIds:item.cueIds.slice(0,1),targetRpe:5};
  })};
 });
 return validatePlanResult({schemaVersion:1,planId,days,warnings:[],rationale:'Reviewed catalog selection with fixed conservative training limits.'},
  {startDate:prepared.startDate,weeklyDays:prepared.weeklyDays,catalogReleaseReady:true,eligibleExercises:prepared.exercises});
}
