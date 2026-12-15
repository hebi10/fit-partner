import {createServer} from 'node:http';
import {PolicyError} from '../core/policy.mjs';
import {MAX_IMAGE_BYTES} from './private-image.mjs';
import {SYNC_HTTP_LIMIT} from './record-sync.mjs';

const routes=new Map([
 ['/v1/profile',new Set(['GET','POST'])],['/v1/account/status',new Set(['GET'])],['/v1/plans/current',new Set(['GET'])],['/v1/billing/config',new Set(['GET'])],
 ...['/v1/privacy/export/profile','/v1/privacy/export/records/manifest','/v1/privacy/export/records/page','/v1/ai/plan','/v1/ai/report-selection','/v1/ai/local-report','/v1/ai/meal-text','/v1/ai/meal-photo','/v1/billing/refresh',
 '/v1/media/consent','/v1/media/upload','/v1/media/read','/v1/media/remove','/v1/media/list','/v1/media/memo',
 '/v1/community-media/consent','/v1/community-media/submit','/v1/community-media/review','/v1/community-media/review-read',
 '/v1/community-media/read','/v1/community-media/feed','/v1/community-media/queue','/v1/community-media/withdraw',
 '/v1/challenge/week','/v1/challenge/consent','/v1/challenge/start','/v1/challenge/event','/v1/community-media/submit-summary',
 '/v1/records/status','/v1/records/consent','/v1/records/read','/v1/records/write','/v1/records/erase',
 '/v1/records/v2/manifest','/v1/records/v2/page','/v1/records/v2/begin','/v1/records/v2/stage','/v1/records/v2/commit','/v1/records/v2/discard',
 '/v1/community-media/report','/v1/community-media/block','/v1/community-media/blocked','/v1/community-media/unblock','/v1/community-media/mine','/v1/community-media/react','/v1/community-media/role'].map(p=>[p,new Set(['POST'])])
]);
const MAX_JSON=64*1024,MAX_UPLOAD=Math.ceil(MAX_IMAGE_BYTES/3)*4+8192,MAX_RESPONSE=MAX_UPLOAD;
const fail=(status,code)=>{throw new PolicyError(status,code)};
function safeCredentials(req){
 const counts={authorization:0,'x-firebase-appcheck':0,'content-type':0};
 for(let i=0;i<req.rawHeaders.length;i+=2){const key=req.rawHeaders[i].toLowerCase();if(Object.hasOwn(counts,key))counts[key]++}
 if(Object.values(counts).some(n=>n>1))fail(400,'ambiguous_headers');
 const authorization=req.headers.authorization,appCheck=req.headers['x-firebase-appcheck'];
 if(typeof authorization!=='string'||!/^Bearer [^\s]{1,8192}$/.test(authorization)||typeof appCheck!=='string'||!/^[^\s]{1,8192}$/.test(appCheck))fail(401,'credentials_required');
 return {authorization,'x-firebase-appcheck':appCheck};
}
async function readBody(req,limit){
 if(!/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(req.headers['content-type']??'')||
    req.headers['content-encoding']!==undefined)fail(415,'json_required');
 const length=req.headers['content-length'];
 if(length!==undefined&&(!/^\d+$/.test(length)||Number(length)>limit))fail(413,'request_too_large');
 const parts=[];let count=0;
 for await(const data of req){
   count+=data.length;
   if(count>limit)fail(413,'request_too_large');
   parts.push(data);
 }
 let value;
 try{value=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(Buffer.concat(parts)))}catch{fail(400,'invalid_json')}
 if(!value||typeof value!=='object'||Array.isArray(value))fail(400,'invalid_json');
 return value;
}
function respond(res,status,data){
 const payload=JSON.stringify(data);
 if(Buffer.byteLength(payload)>MAX_RESPONSE)fail(502,'response_too_large');
 res.writeHead(status,{'content-type':'application/json; charset=utf-8','cache-control':'private, no-store',
  'x-content-type-options':'nosniff','referrer-policy':'no-referrer','content-security-policy':"default-src 'none'; frame-ancestors 'none'",
  'strict-transport-security':'max-age=31536000','content-length':Buffer.byteLength(payload)});
 res.end(payload);
}
/** Explicit ingress contract. TLS termination and IP/edge abuse protection are hosting requirements.
 * No trust in X-Forwarded-* headers. Preflight verifies credentials BEFORE accepting image bytes.
 * Runtime route verifies identity again and enforces the durable UID-scoped rate limits.
 */
export function createRuntimeHttpHandler({runtime,verifyIdentity,maxInflight=8}={}){
 if(typeof runtime!=='function'||typeof verifyIdentity!=='function'||!Number.isInteger(maxInflight)||maxInflight<1||maxInflight>32)throw Error('HTTP configuration required');
 let active=0;
 return async(req,res)=>{
  let acquired=false;
  try{
   if(req.url==='/healthz'&&req.method==='GET'){respond(res,200,{status:'ok'});return}
   // Exact origin-form path only, no query/path traversal/percent aliases.
   if(!routes.has(req.url)||!routes.get(req.url).has(req.method))fail(404,'unknown_route');
   if(req.headers.origin!==undefined)fail(403,'native_client_required');
   if(active>=maxInflight)fail(503,'server_busy');
   active++;acquired=true;
   const headers=safeCredentials(req);
   await verifyIdentity(headers);
   if(req.method==='GET'&&(req.headers['transfer-encoding']!==undefined||Number(req.headers['content-length']??0)>0))fail(400,'unexpected_body');
   const body=req.method==='POST'?await readBody(req,req.url==='/v1/media/upload'?MAX_UPLOAD:['/v1/records/write','/v1/records/v2/stage'].includes(req.url)?SYNC_HTTP_LIMIT:MAX_JSON):undefined;
   const data=await runtime({method:req.method,path:req.url,headers,body});
   respond(res,200,data);
  }catch(e){
   if(!res.headersSent&&!res.destroyed){
    const allowed=e instanceof PolicyError&&Number.isInteger(e.status)&&e.status>=400&&e.status<=599&&/^[a-z0-9_]{1,80}$/.test(e.code);
    respond(res,allowed?e.status:500,{error:allowed?e.code:'runtime_unavailable'});
   }else res.end();
  }finally{
   if(acquired)active--;
   if(!req.complete&&!req.destroyed){res.once('finish',()=>req.destroy());req.resume();}
  }
 };
}
export function createRuntimeHttpServer(options){
 return createServer({requestTimeout:30000,headersTimeout:10000,maxHeaderSize:24576,keepAliveTimeout:5000},createRuntimeHttpHandler(options));
}
