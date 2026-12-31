// Preserve the npm outcome. Do not echo malformed reports, credentials or request bodies.
import { readFileSync } from 'node:fs';

const status = Number(process.argv[3] ?? 0);
try {
  if (!Number.isInteger(status) || status < 0 || status > 255) throw new Error();
  const report = JSON.parse(readFileSync(process.argv[2], 'utf8'));
  const counts = report.metadata?.vulnerabilities;
  if (report.error || !counts || !report.vulnerabilities || Array.isArray(report.vulnerabilities) ||
      typeof report.vulnerabilities !== 'object' ||
      !['high', 'critical'].every(key => Number.isInteger(counts[key]) && counts[key] >= 0)) {
    throw new Error();
  }
  const findings = Object.entries(report.vulnerabilities).map(([name, item]) => ({
    name, severity: item.severity, range: item.range, fixAvailable: item.fixAvailable,
    advisories: item.via?.filter(v => v && typeof v === 'object').map(v => v.url),
  }));
  console.log(JSON.stringify({ counts, findings }, null, 2));
  process.exitCode = status || (counts.high + counts.critical > 0 ? 1 : 0);
} catch {
  console.error('Audit did not return a valid vulnerability report');
  process.exitCode = Number.isInteger(status) && status > 0 && status <= 255 ? status : 2;
}
