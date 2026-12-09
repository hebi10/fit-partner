import { digest, PolicyError } from './policy.mjs';
import { assertDemoEnvironment } from './firebase-demo-ledger.mjs';

// No HTTP listener or real provider; only synthetic operation requests.
// Real prompt, safety output and plan generation remain separate implementation tasks.
export function createDemoGateway({ ledger, verifyIdentity, env=process.env }) {
  assertDemoEnvironment(env);
  if(typeof verifyIdentity!=='function')throw new Error('Identity verifier required');
  return async function handle({method,path,headers,body}) {
    if(method!=='POST'||!['/v1/ai/coach','/v1/ai/nutrition'].includes(path))throw new PolicyError(404,'unsupported_demo_route');
    const uid=await verifyIdentity(headers);
    if(!body||typeof body!=='object'||Array.isArray(body)||Object.keys(body).some(k=>k!=='intent')||
        body.intent!=='synthetic_preview')throw new PolicyError(400,'synthetic_request_only');
    const operation=path.endsWith('/coach')?'coach':'nutrition';
    const reservation=await ledger.reserve(uid,{operation,requestKey:headers['idempotency-key'],contentDigest:digest(operation+':synthetic_preview')});
    if(reservation.replay)return {status:reservation.status,mock:true,replay:true};
    // Local fixture only; never send raw input to a model or external service.
    const done=await ledger.settle(uid,reservation.id,{kind:'completed',actualMilliKrw:0});
    return {status:done.status,mock:true,replay:false};
  };
}
