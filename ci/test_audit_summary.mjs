import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

function audit(content, status) {
  const dir = mkdtempSync(join(tmpdir(), 'fp-audit-'));
  try {
    const file = join(dir, 'audit.json');
    writeFileSync(file, content);
    return spawnSync(process.execPath, [fileURLToPath(new URL('./audit_summary.mjs', import.meta.url)),
      file, String(status)], { encoding: 'utf8' });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

test('valid clean report', () => {
  const result = audit(JSON.stringify({ metadata: { vulnerabilities: { high: 0, critical: 0 } },
    vulnerabilities: {} }), 0);
  assert.equal(result.status, 0);
  assert.deepEqual(JSON.parse(result.stdout).findings, []);
});

test('high finding produces evidence and preserves audit failure', () => {
  const report = JSON.stringify({ metadata: { vulnerabilities: { high: 1, critical: 0 } },
    vulnerabilities: { fixture: { severity: 'high', via: [] } } });
  const result = audit(report, 17);
  assert.equal(result.status, 17);
  assert.equal(JSON.parse(result.stdout).findings[0].severity, 'high');
  assert.equal(audit(report, 0).status, 1);
});

test('malformed input is not echoed and never passes', () => {
  for (const content of ['{private-fixture', '{}', '{"error":"private-fixture"}']) {
    const result = audit(content, 0);
    assert.equal(result.status, 2);
    assert.doesNotMatch(result.stderr, /private-fixture/);
    assert.equal(audit(content, 9).status, 9);
  }
});
