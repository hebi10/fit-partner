import { readFileSync } from 'node:fs';
const levels = ['beginner','intermediate','advanced'];
const normal = x => x.normalize('NFKC').toLocaleLowerCase('ko-KR').replace(/\s+/g,'');
export function loadCatalog() {
  return JSON.parse(readFileSync(new URL('./assets/exercises.v1.json', import.meta.url), 'utf8'));
}
export function validateCatalog(c) {
  if (!c || c.schemaVersion !== 1 || !Array.isArray(c.exercises) || !Array.isArray(c.sources) || !Array.isArray(c.restrictions)) throw new Error('Invalid catalog schema');
  const ids = new Set(c.exercises.map(e=>e.id));
  if (ids.size !== c.exercises.length || ids.size < 50) throw new Error('Duplicate or insufficient exercise IDs');
  const byId = new Map(c.exercises.map(e=>[e.id,e]));
  const sourceIds = new Set(c.sources.map(s=>s.id));
  for (const e of c.exercises) {
    if (!/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(e.id) || typeof e.name !== 'string' || !e.name.trim() || !levels.includes(e.difficulty)) throw new Error('Invalid exercise: '+e.id);
    for (const k of ['aliases','muscles','equipment','cues','warnings','restrictionTags','substituteIds','sourceRefs']) {
      if (!Array.isArray(e[k]) || e[k].some(x=>typeof x!=='string'||!x.trim()) || new Set(e[k]).size!==e[k].length) throw new Error('Invalid '+k+': '+e.id);
    }
    if (!e.movement || !e.muscles.length || !e.cues.length || !e.warnings.length || !e.breathing || !e.sourceRefs.length || !e.restrictionTags.length) throw new Error('Missing content: '+e.id);
    if (e.restrictionTags.some(t=>!c.restrictions.includes(t)) || e.sourceRefs.some(t=>!sourceIds.has(t))) throw new Error('Invalid references: '+e.id);
    if (!['pending','approved'].includes(e.reviewStatus)) throw new Error('Invalid review state');
    if (e.reviewStatus==='approved' && (!e.reviewedAt || !e.reviewer)) throw new Error('Missing review evidence');
    for (const id of e.substituteIds) {
      const target = byId.get(id);
      if (!target || id===e.id || target.movement!==e.movement || !target.muscles.some(m=>e.muscles.includes(m))) throw new Error('Invalid alternative: '+e.id+' '+id);
    }
  }
  if (c.releaseReady === true && c.exercises.some(e=>e.reviewStatus!=='approved')) throw new Error('Unreviewed release');
  return true;
}
export function findExercise(c,id) {
  const result=c.exercises.find(e=>e.id===id);
  if (!result) throw new Error('Unknown exercise ID');
  return result;
}
// Browsing/filtering preview only. Draft records must not be displayed as verified guidance.
export function searchCatalog(c,{query='',muscle,equipment,difficulty}={}) {
  if(typeof query!=='string') throw new Error('Invalid query');
  const q=normal(query);
  return c.exercises.filter(e=>(!q||[e.id,e.name,...e.aliases].some(v=>normal(v).includes(q))) &&
    (!muscle||e.muscles.includes(muscle)) && (!equipment||e.equipment.includes(equipment)) &&
    (!difficulty||e.difficulty===difficulty));
}
// For reviewed release only. A restriction is an exclusion signal, not medical clearance.
export function eligibleForPlan(c,id,{availableEquipment,experience,restrictions,activeSymptoms}={}) {
  const e=findExercise(c,id);
  if(c.releaseReady!==true || e.reviewStatus!=='approved' || !e.reviewer || !e.reviewedAt) return false;
  if(activeSymptoms!==false || !Array.isArray(availableEquipment) || !Array.isArray(restrictions) ||
      restrictions.some(t=>!c.restrictions.includes(t)) || !levels.includes(experience)) return false;
  return levels.indexOf(e.difficulty)<=levels.indexOf(experience) &&
    e.equipment.every(t=>availableEquipment.includes(t)) &&
    e.restrictionTags.every(t=>!restrictions.includes(t));
}
export function alternatives(c,id,context) {
  const e=findExercise(c,id);
  return e.substituteIds.filter(target=>eligibleForPlan(c,target,context)).map(target=>findExercise(c,target));
}
