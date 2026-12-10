// Print package/severity/remediation only. Preserve the original npm audit exit status in CI.
import {readFileSync} from 'node:fs';
const report=JSON.parse(readFileSync(process.argv[2],'utf8'));
if(report.error||!report.metadata?.vulnerabilities||!report.vulnerabilities){
  console.error('Audit did not return a valid vulnerability report');
  process.exitCode=2;
}else{
  console.log(JSON.stringify({counts:report.metadata.vulnerabilities,findings:Object.entries(report.vulnerabilities).map(([name,item])=>({
    name,severity:item.severity,range:item.range,fixAvailable:item.fixAvailable,
    advisories:item.via?.filter(v=>typeof v==='object').map(v=>v.url)
  }))},null,2));
}
