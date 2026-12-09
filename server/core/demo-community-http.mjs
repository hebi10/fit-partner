import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
import {PolicyError} from './policy.mjs';
import {assertDemoEnvironment} from './firebase-demo-ledger.mjs';
const fail=(status,code)=>{throw new PolicyError(status,code)};
const send=(res,status,type,body)=>{
 res.writeHead(status,{'content-type':type,'cache-control':'no-store','x-content-type-options':'nosniff',
   'content-security-policy':"default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'",
   'referrer-policy':'no-referrer'});
 res.end(body);
};
async function readBody(req){
 if(!req.headers['content-type']?.startsWith('application/json'))fail(415,'json_required');
 const chunks=[];let bytes=0;
 for await(const c of req){bytes+=c.length;if(bytes>16384)fail(413,'request_too_large');chunks.push(c);}
 try{return JSON.parse(Buffer.concat(chunks).toString('utf8'))}catch{fail(400,'invalid_json')}
}
function localAddress(addr){return addr==='127.0.0.1'||addr==='::1'||addr==='::ffff:127.0.0.1'}
export function createDemoCommunityHttp({handler,adminLogin,env=process.env}){
 assertDemoEnvironment(env);
 if(typeof handler!=='function'||typeof adminLogin!=='function')throw Error('Demo handlers required');
 const server=createServer({requestTimeout:15000,headersTimeout:10000,maxHeaderSize:16384},async(req,res)=>{
  try{
   if(!localAddress(req.socket.remoteAddress))fail(403,'loopback_only');
   const host=req.headers.host??'';
   if(!/^(?:127\.0\.0\.1|localhost|10\.0\.2\.2):\d+$/.test(host))fail(403,'loopback_host_required');
   if(req.headers.origin&&req.headers.origin!=='http://'+host)fail(403,'origin_mismatch');
   const url=req.url;
   if(req.method==='GET'&&url==='/admin'){
    return send(res,200,'text/html; charset=utf-8',await readFile(new URL('../admin/community.html',import.meta.url)));
   }
   if(req.method==='GET'&&url==='/admin.js'){
    return send(res,200,'text/javascript; charset=utf-8',await readFile(new URL('../admin/community.mjs',import.meta.url)));
   }
   if(req.method!=='POST')fail(404,'unknown_community_route');
   if(req.headers['x-fp-demo']!=='1')fail(403,'demo_header_required');
   const body=await readBody(req);
   const data=url==='/demo/admin-login'?await adminLogin(body):await handler({method:req.method,path:url,headers:req.headers,body});
   return send(res,200,'application/json; charset=utf-8',JSON.stringify(data));
  }catch(e){
   if(!res.headersSent)send(res,e instanceof PolicyError?e.status:500,'application/json; charset=utf-8',JSON.stringify({error:e instanceof PolicyError?e.code:'demo_internal_error'}));
   else res.end();
  }
 });
 // The public constructor only exposes a fixed loopback listener, including in tests.
 return {listen(port=8787){return new Promise((resolve,reject)=>{server.once('error',reject);server.listen(port,'127.0.0.1',()=>{server.removeListener('error',reject);resolve(server.address().port)})})},
   close(){return new Promise((resolve,reject)=>server.close(e=>e?reject(e):resolve()))}};
}
