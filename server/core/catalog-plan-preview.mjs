import { createHash } from 'node:crypto';
import { loadCatalog, validateCatalog, eligibleForPlan } from '../../catalog/catalog.mjs';
import { createPlanPreview } from './plan-engine.mjs';
import { PolicyError } from './policy.mjs';
import { assertDemoEnvironment } from './firebase-demo-ledger.mjs';

const adapter = Object.freeze({ validate: validateCatalog, eligible: eligibleForPlan });
const fail=(status,code)=>{throw new PolicyError(status,code);};

/** No client-provided catalog or review overrides. The deployed file is the only source. */
export function previewFromCanonicalCatalog({profile,startDate,visitOffsets,activeSymptoms}) {
  return createPlanPreview({profile,startDate,visitOffsets,activeSymptoms,
    catalog:loadCatalog(),catalogAdapter:adapter});
}

/** Test-only preview storage. Does not grant a trial, charge a budget or expose HTTP. */
export class DemoPlanPreviewStore {
  #db;
  constructor(db,{env=process.env}={}) {
    assertDemoEnvironment(env);
    if(typeof db?.doc!=='function'||typeof db?.runTransaction!=='function')throw new Error('Firestore adapter required');
    this.#db=db;
  }
  async generate(uid,requestKey,input) {
    if(typeof uid!=='string'||!uid||uid.length>128)fail(401,'unauthenticated');
    if(typeof requestKey!=='string'||! /^[a-zA-Z0-9_-]{12,80}$/.test(requestKey))fail(400,'invalid_request_key');
    if(!input||typeof input!=='object'||Array.isArray(input)||Object.keys(input).some(k=>!['profile','startDate','visitOffsets','activeSymptoms'].includes(k)))fail(400,'unexpected_plan_field');
    // Validate current consent and current canonical catalog before even a cached result.
    const preview=previewFromCanonicalCatalog(input);
    const fingerprint=createHash('sha256').update(JSON.stringify(preview)).digest('hex');
    const owner=createHash('sha256').update(uid).digest('hex');
    const key=createHash('sha256').update(JSON.stringify([uid,requestKey])).digest('hex');
    const ref=this.#db.doc('internalPlanPreviews/'+key);
    return this.#db.runTransaction(async tx=>{
      const found=await tx.get(ref);
      if(found.exists){
        const row=found.data();
        if(row.owner!==owner||row.fingerprint!==fingerprint)fail(409,'preview_revision_conflict');
        return {preview:row.preview,replay:true};
      }
      tx.set(ref,{owner,fingerprint,preview});
      return {preview,replay:false};
    });
  }
}
