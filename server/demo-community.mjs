import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getFirestore} from 'firebase-admin/firestore';
import {assertDemoEnvironment,DEMO_PROJECT} from './core/firebase-demo-ledger.mjs';
import {PolicyError} from './core/policy.mjs';
import {createDemoCommunityIdentity,FirebaseDemoCommunity,createDemoCommunityHandler} from './core/firebase-demo-community.mjs';
import {createDemoCommunityHttp} from './core/demo-community-http.mjs';
assertDemoEnvironment();
const moderators=(process.env.FP_DEMO_MODERATOR_UIDS??'').split(',').map(x=>x.trim()).filter(Boolean);
const app=initializeApp({projectId:DEMO_PROJECT},'community-demo');
const auth=getAuth(app),db=getFirestore(app);
const verifyIdentity=createDemoCommunityIdentity({auth,moderatorUids:moderators});
const handler=createDemoCommunityHandler({verifyIdentity,community:new FirebaseDemoCommunity(db)});
const adminLogin=async body=>{
 if(!body||Object.keys(body).sort().join(',')!=='email,password'||typeof body.email!=='string'||!body.email.endsWith('@example.invalid')||
   body.email.length>254||typeof body.password!=='string'||body.password.length<8||body.password.length>128)throw new PolicyError(400,'fixture_credentials_required');
 // Only the Auth emulator URL allowed by assertDemoEnvironment. Never print credentials, tokens or response.
 const url='http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-emulator-key';
 let response;
 try{response=await fetch(url,{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({...body,returnSecureToken:true}),redirect:'error',signal:AbortSignal.timeout(10000)})}catch{throw new PolicyError(503,'auth_unavailable')}
 if(!response.ok)throw new PolicyError(401,'invalid_credentials');
 const {idToken}=await response.json();
 const actor=await verifyIdentity({authorization:'Bearer '+idToken});
 if(!actor.moderator)throw new PolicyError(403,'moderator_required');
 return {idToken};
};
const http=createDemoCommunityHttp({handler,adminLogin});
await http.listen(8787);
process.stdout.write('Fit Partner demo community: http://127.0.0.1:8787/admin (emulators only)\n');
let closing=false;
async function stop(){if(closing)return;closing=true;await http.close();await db.terminate();await deleteApp(app);}
process.once('SIGINT',stop);process.once('SIGTERM',stop);
