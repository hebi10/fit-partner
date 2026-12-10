import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getFirestore} from 'firebase-admin/firestore';
import {assertDemoEnvironment,DEMO_PROJECT} from './core/firebase-demo-ledger.mjs';
import {createRuntime} from './runtime/create-runtime.mjs';
import {createRuntimeHttpServer} from './runtime/http-boundary.mjs';
import {createFirebaseIdentityVerifier} from './core/firebase-identity.mjs';
assertDemoEnvironment();
const app=initializeApp({projectId:DEMO_PROJECT},'android-runtime-e2e');
const auth=getAuth(app),db=getFirestore(app);
const identity={auth,allowedAppIds:['fixture-app'],appCheck:{async verifyToken(token){if(token!=='fixture-app-check')throw Error('Fixture token required');return {appId:'fixture-app'}}}};
const server=createRuntimeHttpServer({runtime:createRuntime({...identity,db,features:{profile:true}}),verifyIdentity:createFirebaseIdentityVerifier(identity)});
await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(8788,'127.0.0.1',resolve)});
let stopping=false;
async function stop(){if(stopping)return;stopping=true;await new Promise(resolve=>server.close(resolve));await db.terminate();await deleteApp(app);}
process.once('SIGTERM',stop);process.once('SIGINT',stop);
