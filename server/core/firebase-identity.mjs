import { PolicyError } from './policy.mjs';

export function createFirebaseIdentityVerifier({ auth, appCheck, allowedAppIds, recentAuthMs=null, clock=()=>Date.now() }) {
  if (typeof auth?.verifyIdToken !== 'function' || typeof appCheck?.verifyToken !== 'function' ||
      !Array.isArray(allowedAppIds) || !allowedAppIds.length || allowedAppIds.some(v=>typeof v!=='string'||!v)) throw new Error('Firebase verifier configuration required');
  if(recentAuthMs!==null&&(!Number.isSafeInteger(recentAuthMs)||recentAuthMs<1||recentAuthMs>10*60*1000))
    throw new Error('Recent authentication configuration required');
  const appIds = new Set(allowedAppIds);
  return async function verify(headers) {
    const authorization = headers?.authorization;
    const appToken = headers?.['x-firebase-appcheck'];
    const match = typeof authorization === 'string' && /^Bearer ([^\s]{1,8192})$/.exec(authorization);
    if (!match || typeof appToken !== 'string' || !appToken || appToken.length > 8192) throw new PolicyError(401,'credentials_required');
    let token, checkedApp;
    try {
      token = await auth.verifyIdToken(match[1], true);
      checkedApp = await appCheck.verifyToken(appToken);
    } catch {
      throw new PolicyError(401,'invalid_credentials');
    }
    if (typeof token?.uid !== 'string' || !token.uid || token.uid.length>128 ||
        !appIds.has(checkedApp?.appId)) throw new PolicyError(403,'identity_not_allowed');
    if(recentAuthMs!==null){
      const now=clock(),authTime=token.auth_time;
      // Firebase auth_time (not iat): token refresh alone must not satisfy recent sign-in.
      if(!Number.isSafeInteger(now)||!Number.isSafeInteger(authTime)||authTime<0||
         authTime>Math.floor(now/1000)||now-authTime*1000>recentAuthMs)
        throw new PolicyError(401,'recent_auth_required');
    }
    return token.uid;
  };
}
