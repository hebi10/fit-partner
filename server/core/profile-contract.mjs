import { PolicyError } from './policy.mjs';
const reject = code => { throw new PolicyError(400, code); };
const goals=new Set(['fat_loss','muscle_gain','fitness']);
const experiences=new Set(['beginner','intermediate']);
const restrictions=new Set(['shoulder','elbow','wrist','hip','knee','ankle','lower_back']);
const fields=new Set(['consentVersion','adultConfirmed','termsAccepted','privacyAccepted','healthDataAccepted','externalAiAccepted','heightCm','weightKg','goal','experience','weeklyDays','equipmentIds','restrictions','timezone']);
function measure(value,min,max) {
  if(value==null)return null;
  if(typeof value!=='string'||!/^\d{1,3}(?:\.\d{1,2})?$/.test(value)||Number(value)<min||Number(value)>max)reject('invalid_measurement');
  return String(Number(value));
}
function list(value,valid,limit) {
  if(!Array.isArray(value)||value.length>limit||value.some(x=>typeof x!=='string'||!valid(x))||new Set(value).size!==value.length)reject('invalid_list');
  return [...value].sort();
}
export function validateProfile(input) {
  if(!input||typeof input!=='object'||Array.isArray(input)||Object.keys(input).some(k=>!fields.has(k)))reject('unexpected_profile_field');
  if(input.consentVersion!=='v1'||input.adultConfirmed!==true||input.termsAccepted!==true||input.privacyAccepted!==true)reject('required_consent');
  for(const k of ['healthDataAccepted','externalAiAccepted'])if(typeof input[k]!=='boolean')reject('invalid_consent');
  if(!goals.has(input.goal)||!experiences.has(input.experience)||![3,4].includes(input.weeklyDays))reject('invalid_training_profile');
  const equipmentIds=list(input.equipmentIds,x=>/^[a-z][a-z0-9_]{0,47}$/.test(x),100);
  const restrictionTags=list(input.restrictions,x=>restrictions.has(x),7);
  const heightCm=measure(input.heightCm,80,250),weightKg=measure(input.weightKg,20,500);
  if(!input.healthDataAccepted&&(heightCm!==null||weightKg!==null||restrictionTags.length))reject('health_consent_required');
  if(typeof input.timezone!=='string'||input.timezone.length>64)reject('invalid_timezone');
  try{new Intl.DateTimeFormat('en',{timeZone:input.timezone}).format(new Date(0));}catch{reject('invalid_timezone');}
  return {consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:input.healthDataAccepted,externalAiAccepted:input.externalAiAccepted,
    heightCm,weightKg,goal:input.goal,experience:input.experience,weeklyDays:input.weeklyDays,equipmentIds,restrictions:restrictionTags,timezone:input.timezone};
}
// No UID, consent token, measurements, email or unrestricted free text is sent upstream.
// This payload is a reviewed contract only; calling an AI provider is not part of this module.
export function minimalPlanInput(profile, permittedExerciseIds) {
  const p=validateProfile(profile);
  if(!p.healthDataAccepted||!p.externalAiAccepted)throw new PolicyError(403,'ai_consent_required');
  const ids=list(permittedExerciseIds,x=>/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(x),200);
  if(!ids.length)throw new PolicyError(409,'reviewed_catalog_required');
  return {schemaVersion:1,goal:p.goal,experience:p.experience,weeklyDays:p.weeklyDays,allowedExerciseIds:ids};
}
