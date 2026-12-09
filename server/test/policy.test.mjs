import test from 'node:test';
import assert from 'node:assert/strict';
import { InMemoryPolicy, TRIAL_MS, digest } from '../core/policy.mjs';
import { makeMockGateway } from '../core/mock-gateway.mjs';

const START = Date.parse('2026-12-09T00:00:00Z');
const active = { accountActive: true, adult: true, aiConsent: true, consentVersion: 'v1' };
const eligible = { ...active, state: 'trial_eligible', trialConsent: true };
const paid = { ...active, state: 'paid_active', verified: true, verifiedAt: START, paidStart: START - 1, paidExpiresAt: START + 86400000, billingWindow: 'fixture-1' };
const req = (operation, key, options = {}) => ({ operation, requestKey: 'fixture_key_' + key, contentDigest: digest('fixture-' + key), ...options });
function setup(cap = 9_000_000) {
  let now = START;
  const p = new InMemoryPolicy({ globalMonthlyBudgetMilliKrw: cap, clock: () => now });
  p.putVerifiedUser('alice', eligible);
  p.putVerifiedUser('bob', paid);
  return { p, advance: ms => { now += ms; } };
}
const error = (code, fn) => assert.throws(fn, e => e.code === code);
const complete = (p, uid, r, cost = 100) => p.settle(uid, r.id, { kind: 'completed', actualMilliKrw: cost });

test('anonymous, inactive, minor and revoked consent are denied before provider', () => {
  const {p} = setup();
  error('unauthenticated', () => p.reserve(null, req('coach', 'a')));
  for (const fields of [{adult:false}, {aiConsent:false}, {accountActive:false}, {consentVersion:'old'}]) {
    p.putVerifiedUser('bob', {...paid, ...fields});
    error('consent_or_account_required', () => p.reserve('bob', req('coach', 'a')));
  }
});
test('client UID, price, prompt or arbitrary fields rejected', () => {
  const {p} = setup();
  for (const fields of [{uid:'alice'}, {cost:1}, {model:'other'}, {prompt:'anything'}]) {
    error('unexpected_field', () => p.reserve('bob', req('coach','b', fields)));
  }
});
test('trial activates only after validated plan and exactly 168h; no second grant', () => {
  const {p, advance} = setup();
  error('entitlement_required', () => p.reserve('alice', req('coach','a')));
  const r = p.reserve('alice', req('plan','start'), {trialStart:true});
  assert.equal(p.getVerifiedState('alice').trialEverUsed, undefined);
  const s = p.settle('alice', r.id, {kind:'completed', actualMilliKrw:1000, planValidated:true, planId:'synthetic-plan'});
  assert.equal(s.expiresAt, START + TRIAL_MS);
  assert.equal(p.getVerifiedState('alice').trialEverUsed, true);
  error('trial_ineligible', () => p.reserve('alice', req('plan','again'), {trialStart:true}));
  advance(TRIAL_MS);
  error('entitlement_required', () => p.reserve('alice', req('coach','expired')));
  p.putVerifiedUser('alice', eligible);
  error('trial_ineligible', () => p.reserve('alice', req('plan','reset'), {trialStart:true}));
});
test('trial result unknown blocks repeated upstream cost', () => {
  const {p} = setup();
  const r = p.reserve('alice', req('plan','uncertain'), {trialStart:true});
  p.settle('alice', r.id, {kind:'unknown'});
  assert.equal(p.reserve('alice', req('plan','uncertain'), {trialStart:true}).replay, true);
  error('request_in_flight', () => p.reserve('alice', req('plan','second'), {trialStart:true}));
  assert.notEqual(p.getVerifiedState('alice').state,'trial_active');
});
test('explicitly not sent releases reservation; attempts capped', () => {
  const {p} = setup();
  for (const k of ['one','two']) {
    const r = p.reserve('alice', req('plan',k), {trialStart:true});
    p.settle('alice', r.id, {kind:'not_sent'});
  }
  error('trial_attempt_cap', () => p.reserve('alice', req('plan','three'), {trialStart:true}));
});
test('failed validation does not activate trial', () => {
  const {p} = setup();
  const r=p.reserve('alice', req('plan','invalid'), {trialStart:true});
  assert.equal(p.settle('alice',r.id,{kind:'completed',actualMilliKrw:100,planValidated:false}).trialActivated,false);
  assert.equal(p.getVerifiedState('alice').state,'trial_eligible');
});
test('paid entitlement fails closed for pending, hold, expiry and stale verification', () => {
  const {p, advance} = setup();
  for (const state of ['pending','hold','revoked','expired']) {
    p.putVerifiedUser('bob',{...paid,state});
    error('entitlement_required', () => p.reserve('bob', req('coach','paid')));
  }
  p.putVerifiedUser('bob', paid);
  advance(15*60_000+1);
  error('entitlement_required', () => p.reserve('bob', req('coach','stale')));
});
test('idempotency key cannot change input or cross user settlement', () => {
  const {p} = setup();
  const r=p.reserve('bob',req('coach','same'));
  assert.equal(p.reserve('bob',req('coach','same')).replay,true);
  error('idempotency_conflict',()=>p.reserve('bob',req('nutrition','same')));
  error('reservation_not_found',()=>p.settle('alice',r.id,{kind:'not_sent'}));
  complete(p,'bob',r);
  assert.equal(p.reserve('bob',req('coach','same')).status,'settled');
});
test('quota and period deduplication', () => {
  const {p} = setup();
  for(let i=0;i<20;i++) complete(p,'bob',p.reserve('bob',req('coach','q'+i)));
  error('usage_limit',()=>p.reserve('bob',req('coach','q21')));
  complete(p,'bob',p.reserve('bob',req('report','r1',{periodKey:'week:2026-W50'})));
  error('report_period_exists',()=>p.reserve('bob',req('report','r2',{periodKey:'week:2026-W50'})));
});
test('global cap reserves before call; unknown cost retained; overage accounted', () => {
  const {p} = setup(3000);
  const r=p.reserve('bob',req('coach','cap'));
  complete(p,'bob',r,3001);
  error('budget_limit',()=>p.reserve('bob',req('coach','cap2')));
});
test('trial photo, invalid STT and invalid period blocked', () => {
  const {p} = setup();
  const r=p.reserve('alice',req('plan','trial'),{trialStart:true});
  p.settle('alice',r.id,{kind:'completed',actualMilliKrw:0,planValidated:true,planId:'mock'});
  error('operation_not_in_tier',()=>p.reserve('alice',req('photo','x')));
  error('invalid_units',()=>p.reserve('bob',req('stt','x',{units:61})));
  error('invalid_period',()=>p.reserve('bob',req('report','x')));
});
test('mock gateway authenticates, suppresses repeated provider calls', async () => {
  const {p} = setup(); let calls=0;
  const gateway=makeMockGateway({policy:p, authenticate: async t=>t==='fixture-valid'?'bob':null,
    provider:async()=>{calls++; return {kind:'completed',actualMilliKrw:50};}});
  await assert.rejects(gateway('invalid',req('coach','gateway')),e=>e.code==='unauthenticated');
  const first=await gateway('fixture-valid',req('coach','gateway'));
  assert.equal(first.mock,true); assert.equal(first.status,'settled');
  await gateway('fixture-valid',req('coach','gateway'));
  assert.equal(calls,1);
});
test('mock provider failure is not treated as no cost', async () => {
  const {p}=setup();
  const gateway=makeMockGateway({policy:p,authenticate:async()=> 'bob',provider:async()=>{throw new Error('synthetic timeout');}});
  await assert.rejects(gateway('fixture-valid',req('coach','timeout')),e=>e.code==='provider_result_unknown');
  error('request_in_flight',()=>p.reserve('bob',req('coach','next')));
});
