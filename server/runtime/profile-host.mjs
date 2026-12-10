// Startup candidate for a separately approved managed HTTPS service. Importing has no side effects.
import {initializeApp,applicationDefault,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getAppCheck} from 'firebase-admin/app-check';
import {getFirestore} from 'firebase-admin/firestore';
import {createRuntime} from './create-runtime.mjs';
import {createFirebaseIdentityVerifier} from '../core/firebase-identity.mjs';
import {createRuntimeHttpServer} from './http-boundary.mjs';

export function reviewedProfileHostConfig(env){
 if(env.FP_PROFILE_RUNTIME_ENABLED!=='true'||env.FP_REVIEWED_POLICIES_VERSION!=='v1'||env.FP_MANAGED_HTTPS_INGRESS!=='true')throw Error('Profile runtime not approved/configured');
 if(Object.keys(env).some(k=>k.includes('EMULATOR_HOST')&&env[k]))throw Error('Production host cannot use emulators');
 const projectId=env.FP_FIREBASE_PROJECT_ID,appId=env.FP_ANDROID_APP_ID;
 if(typeof projectId!=='string'||! /^[a-z][a-z0-9-]{4,28}[a-z0-9]$/.test(projectId)||projectId.startsWith('demo-')||
    typeof appId!=='string'||!/^1:[0-9]{6,20}:android:[a-f0-9]{8,64}$/.test(appId))throw Error('Explicit Firebase project and Android app required');
 if(env.GCLOUD_PROJECT&&env.GCLOUD_PROJECT!==projectId||env.GOOGLE_CLOUD_PROJECT&&env.GOOGLE_CLOUD_PROJECT!==projectId)throw Error('Project mismatch');
 const port=Number(env.PORT??8080);if(!Number.isInteger(port)||port<1024||port>65535)throw Error('Invalid port');
 return {projectId,appId,port};
}
export function buildProfileHost(env=process.env){
 const config=reviewedProfileHostConfig(env);
 const app=initializeApp({projectId:config.projectId,credential:applicationDefault()},'fp-profile-runtime');
 const auth=getAuth(app),appCheck=getAppCheck(app),db=getFirestore(app);
 const identity={auth,appCheck,allowedAppIds:[config.appId]};
 // Deliberately profile/status only. Paid AI, photo, public community and Play remain off.
 const runtime=createRuntime({...identity,db,features:{profile:true}});
 const server=createRuntimeHttpServer({runtime,verifyIdentity:createFirebaseIdentityVerifier(identity),maxInflight:8});
 return {server,port:config.port,async dispose(){await db.terminate();await deleteApp(app)}};
}
