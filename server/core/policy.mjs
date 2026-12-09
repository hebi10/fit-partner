// Local policy reference. No HTTP listener, Firebase Admin SDK, secrets or external AI calls.
import { createHash } from 'node:crypto';

export const TRIAL_MS = 168 * 60 * 60 * 1000;
export const POLICY_VERSION = 'fp05-draft-1';
const LIMITS = Object.freeze({
  trial: { budget: 500_000, operations: { plan: [2, 2], coach: [40, 10], nutrition: [10, 2], report: [1, 1], stt: [300, 300] } },
  paid: { budget: 1_000_000, operations: { plan: [8, 2], coach: [200, 20], nutrition: [60, 3], report: [36, 36], stt: [1200, 1200], photo: [20, 20] } }
});
// Illustrative conservative reservation amounts in milli-KRW, not measured provider prices.
const RATE = Object.freeze({ plan: 20_000, coach: 2_000, nutrition: 4_000, report: 8_000, stt: 250, photo: 10_000 });
const OPS = new Set(Object.keys(RATE));
const keyPattern = /^[a-zA-Z0-9_-]{12,80}$/;
const day = now => new Date(now).toISOString().slice(0, 10);
const month = now => new Date(now).toISOString().slice(0, 7);
const fail = (status, code) => { throw new PolicyError(status, code); };
export class PolicyError extends Error {
  constructor(status, code) { super(code); this.status = status; this.code = code; }
}
function safeInt(value, min, max) {
  return Number.isSafeInteger(value) && value >= min && value <= max;
}
function validateRequest(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) fail(400, 'invalid_request');
  const allowed = new Set(['operation', 'requestKey', 'units', 'contentDigest', 'periodKey']);
  if (Object.keys(input).some(k => !allowed.has(k))) fail(400, 'unexpected_field');
  const { operation, requestKey, contentDigest, periodKey } = input;
  const units = input.units ?? 1;
  if (!OPS.has(operation) || typeof requestKey !== 'string' || !keyPattern.test(requestKey)) fail(400, 'invalid_request');
  if (typeof contentDigest !== 'string' || !/^[a-f0-9]{64}$/.test(contentDigest)) fail(400, 'invalid_digest');
  if (!safeInt(units, 1, operation === 'stt' ? 60 : 1)) fail(400, 'invalid_units');
  if (operation === 'report') {
    if (typeof periodKey !== 'string' || !/^(day:\d{4}-\d{2}-\d{2}|week:\d{4}-W\d{2}|month:\d{4}-\d{2})$/.test(periodKey)) fail(400, 'invalid_period');
  } else if (periodKey !== undefined) fail(400, 'unexpected_period');
  const fingerprint = createHash('sha256').update(JSON.stringify([operation, units, contentDigest, periodKey ?? null])).digest('hex');
  return { operation, requestKey, units, contentDigest, periodKey, fingerprint };
}
export class InMemoryPolicy {
  #entries = new Map();
  #users = new Map();
  #sequence = 0;
  #globalLimit;
  #clock;
  constructor({ globalMonthlyBudgetMilliKrw, clock = () => Date.now() }) {
    if (!safeInt(globalMonthlyBudgetMilliKrw, 1, Number.MAX_SAFE_INTEGER)) throw new Error('Explicit operator cap required');
    this.#globalLimit = globalMonthlyBudgetMilliKrw;
    this.#clock = clock;
  }
  // Only trusted adapter/test fixture may populate users. Not a public HTTP operation.
  putVerifiedUser(uid, record) {
    if (typeof uid !== 'string' || !uid || !record || typeof record !== 'object') throw new Error('Invalid trusted record');
    const old = this.#users.get(uid);
    const incoming = structuredClone(record);
    if (old?.trialEverUsed) incoming.trialEverUsed = true;
    this.#users.set(uid, incoming);
  }
  #requireUser(uid) {
    if (typeof uid !== 'string' || !uid) fail(401, 'unauthenticated');
    const u = this.#users.get(uid);
    if (!u || u.accountActive !== true || u.adult !== true || u.aiConsent !== true || u.consentVersion !== 'v1') fail(403, 'consent_or_account_required');
    return u;
  }
  #scope(uid, u, now, trialStart) {
    if (trialStart) {
      if (u.state !== 'trial_eligible' || u.trialEverUsed || u.trialConsent !== true) fail(403, 'trial_ineligible');
      return { tier: 'trial', window: 'trial:' + uid, starter: true };
    }
    if (u.state === 'trial_active' && safeInt(u.trialExpiresAt, now + 1, Number.MAX_SAFE_INTEGER) &&
        safeInt(u.trialStartedAt, 0, now)) return { tier: 'trial', window: 'trial:' + uid, starter: false };
    if (['paid_active', 'paid_canceled', 'paid_grace'].includes(u.state) && u.verified === true &&
        safeInt(u.verifiedAt, 0, now) && now - u.verifiedAt <= 15 * 60_000 &&
        safeInt(u.paidStart, 0, now) && safeInt(u.paidExpiresAt, now + 1, Number.MAX_SAFE_INTEGER) &&
        typeof u.billingWindow === 'string' && u.billingWindow.length > 0) {
      return { tier: 'paid', window: 'paid:' + uid + ':' + u.billingWindow, starter: false };
    }
    fail(403, 'entitlement_required');
  }
  // Synchronous in-memory transaction model. Production must use durable atomic storage.
  reserve(uid, input, { trialStart = false } = {}) {
    const now = this.#clock();
    const u = this.#requireUser(uid);
    const req = validateRequest(input);
    if (trialStart && req.operation !== 'plan') fail(400, 'trial_plan_only');
    const id = createHash('sha256').update(JSON.stringify([uid, req.requestKey])).digest('hex');
    const prior = this.#entries.get(id);
    if (prior) {
      if (prior.fingerprint !== req.fingerprint || prior.starter !== trialStart) fail(409, 'idempotency_conflict');
      // Replays cannot trigger another provider call; only return a non-sensitive state.
      return { id, status: prior.status, replay: true, warning: prior.warning };
    }
    const scope = this.#scope(uid, u, now, trialStart);
    const limits = LIMITS[scope.tier];
    const opLimit = limits.operations[req.operation];
    if (!opLimit) fail(403, 'operation_not_in_tier');
    const entries = [...this.#entries.values()];
    const userEntries = entries.filter(e => e.uid === uid);
    if (userEntries.some(e => ['reserved', 'unknown'].includes(e.status))) fail(409, 'request_in_flight');
    const scoped = userEntries.filter(e => e.window === scope.window);
    const counted = scoped.filter(e => e.status !== 'released');
    if (trialStart && scoped.filter(e => e.starter).length >= 2) fail(429, 'trial_attempt_cap');
    if (req.operation === 'report' && (scope.tier === 'trial' && !req.periodKey.startsWith('week:'))) fail(403, 'trial_weekly_report_only');
    if (req.periodKey && counted.some(e => e.operation === 'report' && e.periodKey === req.periodKey)) fail(409, 'report_period_exists');
    const units = list => list.reduce((sum,e) => sum + (e.operation === req.operation ? e.units : 0), 0);
    if (units(counted) + req.units > opLimit[0] || units(counted.filter(e => e.day === day(now))) + req.units > opLimit[1]) fail(429, 'usage_limit');
    const cost = RATE[req.operation] * req.units;
    const spent = list => list.reduce((sum,e) => sum + (e.status === 'released' ? 0 : e.status === 'settled' ? e.actual : e.reserved), 0);
    const userTotal = spent(scoped);
    const globalTotal = spent(entries.filter(e => e.month === month(now) || ['reserved', 'unknown'].includes(e.status)));
    if (userTotal + cost > limits.budget || globalTotal + cost > this.#globalLimit) fail(429, 'budget_limit');
    const warning = userTotal + cost >= limits.budget * 0.8 || globalTotal + cost >= this.#globalLimit * 0.8;
    this.#entries.set(id, { ...req, uid, id, serial: ++this.#sequence, starter: trialStart, window: scope.window, day: day(now), month: month(now),
      status: 'reserved', reserved: cost, actual: null, warning, version: POLICY_VERSION });
    return { id, status: 'reserved', replay: false, warning };
  }
  // Provider-side settlement. No client operation can supply costs or trial verification.
  settle(uid, id, result) {
    const e = this.#entries.get(id);
    if (!e || e.uid !== uid) fail(404, 'reservation_not_found');
    if (!['reserved', 'unknown'].includes(e.status)) return { status: e.status, replay: true };
    if (result.kind === 'unknown') { e.status = 'unknown'; return { status: e.status }; }
    if (result.kind === 'not_sent') {
      // Only trusted provider adapter can assert that no upstream request occurred.
      e.status = 'released'; e.actual = 0; return { status: e.status };
    }
    if (result.kind !== 'completed' || !safeInt(result.actualMilliKrw, 0, Number.MAX_SAFE_INTEGER)) fail(400, 'invalid_settlement');
    e.actual = result.actualMilliKrw;
    e.status = 'settled';
    // Even over-reservation is charged; subsequent reservations are blocked by total.
    if (e.starter && result.planValidated === true && typeof result.planId === 'string' && result.planId.length > 0) {
      const u = this.#users.get(uid);
      if (!u || u.state !== 'trial_eligible' || u.trialEverUsed || !u.accountActive || !u.aiConsent || !u.adult || !u.trialConsent) return { status: e.status, trialActivated: false };
      const started = this.#clock();
      this.#users.set(uid, { ...u, state: 'trial_active', trialEverUsed: true, trialStartedAt: started, trialExpiresAt: started + TRIAL_MS, planId: result.planId });
      return { status: e.status, trialActivated: true, expiresAt: started + TRIAL_MS };
    }
    return { status: e.status, trialActivated: false };
  }
  // Bounded demo persistence only. Never deserialize client-provided state.
  exportSnapshot() {
    return structuredClone({ schema: 1, sequence: this.#sequence, users: [...this.#users], entries: [...this.#entries] });
  }
  static restoreSnapshot(snapshot, options) {
    const p = new InMemoryPolicy(options);
    if (snapshot === null) return p;
    if (snapshot.schema !== 1 || !Array.isArray(snapshot.users) || !Array.isArray(snapshot.entries) || !safeInt(snapshot.sequence,0,Number.MAX_SAFE_INTEGER)) throw new Error('Invalid internal snapshot');
    p.#users = new Map(structuredClone(snapshot.users));
    p.#entries = new Map(structuredClone(snapshot.entries));
    p.#sequence = snapshot.sequence;
    return p;
  }
  // Test-only readback, no raw payloads or production data.
  getVerifiedState(uid) { const u = this.#users.get(uid); return u ? structuredClone(u) : null; }
}
export const digest = syntheticText => createHash('sha256').update(syntheticText).digest('hex');
