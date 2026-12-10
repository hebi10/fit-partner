import {buildProfileHost} from './runtime/profile-host.mjs';
// This file is never invoked by CI or a deployment workflow. Managed HTTPS ingress must be separately configured.
let host;
try{
 host=buildProfileHost();
 await new Promise((resolve,reject)=>{host.server.once('error',reject);host.server.listen(host.port,'0.0.0.0',()=>{host.server.removeListener('error',reject);resolve()})});
 process.stdout.write('Fit Partner profile listener ready\n');
}catch{
 process.stderr.write('Profile service configuration or startup failed\n');process.exitCode=1;
 if(host)await host.dispose().catch(()=>{});
}
if(host&&host.server.listening){
 let stopping=false;
 async function stop(){if(stopping)return;stopping=true;await new Promise(resolve=>host.server.close(resolve));await host.dispose().catch(()=>{});}
 process.once('SIGTERM',stop);process.once('SIGINT',stop);
}
