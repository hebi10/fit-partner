// Explicitly test-only gateway. It accepts a fixture authenticator and never opens a socket.
import { PolicyError } from './policy.mjs';

export function makeMockGateway({ policy, authenticate, provider }) {
  if (typeof authenticate !== 'function' || typeof provider !== 'function') throw new Error('Test adapters required');
  return async function request(token, body, { trialStart = false } = {}) {
    const uid = await authenticate(token);
    if (!uid) throw new PolicyError(401, 'unauthenticated');
    const reservation = policy.reserve(uid, body, { trialStart });
    if (reservation.replay) return { ...reservation, mock: true };
    let result;
    try {
      result = await provider({ operation: body.operation, units: body.units ?? 1, trialStart });
    } catch {
      policy.settle(uid, reservation.id, { kind: 'unknown' });
      throw new PolicyError(503, 'provider_result_unknown');
    }
    const settlement = policy.settle(uid, reservation.id, result);
    return { ...reservation, ...settlement, mock: true };
  };
}
