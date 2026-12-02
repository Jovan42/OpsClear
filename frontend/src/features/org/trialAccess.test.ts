import { describe, expect, it } from 'vitest';
import type { OrgAccessResponse, OrgAccessState } from '../../types';
import type { OrgSubscriptionResponse } from '../../types';
import { canStartCheckout, hadPaidSubscription, isOrgOwner, isPaywalled, trialBanner, trialDaysLeft } from './trialAccess';

const NOW = new Date('2026-12-10T12:00:00Z');
const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const inMs = (ms: number) => new Date(NOW.getTime() + ms).toISOString();

function access(state: OrgAccessState, overrides: Partial<OrgAccessResponse> = {}): OrgAccessResponse {
  return {
    state,
    trialEndsAt: inMs(12 * DAY),
    maxMembers: 5,
    maxProjects: 3,
    memberCount: 1,
    pendingInviteCount: 0,
    activeProjectCount: 0,
    lockoutEnabled: false,
    ...overrides,
  };
}

describe('trialDaysLeft', () => {
  it.each([
    [12 * DAY, 12],
    [2 * DAY + HOUR, 3],
    [3 * DAY, 3],
    [HOUR, 1],
    [1, 1],
    [0, 0],
    [-DAY, 0],
  ])('%i ms left is %i days, rounded up', (msLeft, days) => {
    expect(trialDaysLeft(inMs(msLeft), NOW)).toBe(days);
  });

  it('is 0 for a date it cannot read', () => {
    expect(trialDaysLeft('not a date', NOW)).toBe(0);
  });
});

describe('trialBanner', () => {
  describe('during the trial', () => {
    it('shows the Owner the days left for the whole trial', () => {
      expect(trialBanner(access('TRIAL', { trialEndsAt: inMs(29 * DAY) }), true, NOW))
        .toEqual({ kind: 'trial', days: 29, contactUs: true });
    });

    it('offers the Owner "contact us" while the lock-out switch is off, Subscribe once it is on', () => {
      expect(trialBanner(access('TRIAL'), true, NOW)).toEqual({ kind: 'trial', days: 12, contactUs: true });
      expect(trialBanner(access('TRIAL', { lockoutEnabled: true }), true, NOW))
        .toEqual({ kind: 'trial', days: 12, contactUs: false });
    });

    it('shows admins and members nothing before the last 3 days', () => {
      expect(trialBanner(access('TRIAL'), false, NOW)).toBeNull();
      expect(trialBanner(access('TRIAL', { trialEndsAt: inMs(3 * DAY + HOUR) }), false, NOW)).toBeNull();
    });

    it.each([
      [3 * DAY, 3],
      [2 * DAY, 2],
      [HOUR, 1],
    ])('shows admins and members "ends in N days" in the last 3 days (%i ms left)', (msLeft, days) => {
      expect(trialBanner(access('TRIAL', { trialEndsAt: inMs(msLeft) }), false, NOW))
        .toEqual({ kind: 'trialEndingSoon', days });
      expect(trialBanner(access('TRIAL', { trialEndsAt: inMs(msLeft), lockoutEnabled: true }), false, NOW))
        .toEqual({ kind: 'trialEndingSoon', days });
    });

    it('counts at least 1 day while the backend still says TRIAL after the end time', () => {
      expect(trialBanner(access('TRIAL', { trialEndsAt: inMs(-HOUR) }), true, NOW))
        .toEqual({ kind: 'trial', days: 1, contactUs: true });
    });
  });

  describe('after the trial', () => {
    it('tells everyone the trial ended while the lock-out switch is off', () => {
      const locked = access('LOCKED', { trialEndsAt: inMs(-DAY) });
      expect(trialBanner(locked, true, NOW)).toEqual({ kind: 'trialEnded' });
      expect(trialBanner(locked, false, NOW)).toEqual({ kind: 'trialEnded' });
    });

    it('says the subscription ended, not the trial, for an org that paid before', () => {
      const locked = access('LOCKED', { trialEndsAt: inMs(-40 * DAY) });
      expect(trialBanner(locked, true, NOW, true)).toEqual({ kind: 'subscriptionEnded' });
      expect(trialBanner(locked, false, NOW, true)).toEqual({ kind: 'subscriptionEnded' });
      expect(trialBanner({ ...locked, lockoutEnabled: true }, true, NOW, true)).toBeNull();
    });

    it('shows no banner once the lock-out switch is on: the paywall takes over', () => {
      const locked = access('LOCKED', { trialEndsAt: inMs(-DAY), lockoutEnabled: true });
      expect(trialBanner(locked, true, NOW)).toBeNull();
      expect(trialBanner(locked, false, NOW)).toBeNull();
    });
  });

  it.each(['PAID', 'INTERNAL'] as const)('is hidden for a %s org, for the Owner and the others', (state) => {
    expect(trialBanner(access(state, { trialEndsAt: inMs(2 * DAY) }), true, NOW)).toBeNull();
    expect(trialBanner(access(state, { trialEndsAt: inMs(2 * DAY) }), false, NOW)).toBeNull();
  });

  it('is hidden until the org has loaded', () => {
    expect(trialBanner(null, true, NOW)).toBeNull();
    expect(trialBanner(undefined, false, NOW)).toBeNull();
  });
});

describe('isPaywalled', () => {
  it('is true only for a locked org with the lock-out switch on', () => {
    expect(isPaywalled(access('LOCKED', { lockoutEnabled: true }))).toBe(true);
    expect(isPaywalled(access('LOCKED'))).toBe(false);
    expect(isPaywalled(access('TRIAL', { lockoutEnabled: true }))).toBe(false);
    expect(isPaywalled(access('PAID', { lockoutEnabled: true }))).toBe(false);
    expect(isPaywalled(access('INTERNAL', { lockoutEnabled: true }))).toBe(false);
    expect(isPaywalled(null)).toBe(false);
  });
});

describe('isOrgOwner', () => {
  it('is the org creator', () => {
    expect(isOrgOwner({ createdBy: 'u-1' }, 'u-1')).toBe(true);
    expect(isOrgOwner({ createdBy: 'u-1' }, 'u-2')).toBe(false);
    expect(isOrgOwner(null, 'u-1')).toBe(false);
    expect(isOrgOwner({ createdBy: 'u-1' }, null)).toBe(false);
  });
});

describe('canStartCheckout', () => {
  it('hides the checkout from trial and locked orgs while the lock-out switch is off', () => {
    expect(canStartCheckout(access('TRIAL'))).toBe(false);
    expect(canStartCheckout(access('LOCKED'))).toBe(false);
  });

  it('offers it to everyone once the lock-out switch is on', () => {
    for (const state of ['TRIAL', 'LOCKED', 'PAID', 'INTERNAL'] as const) {
      expect(canStartCheckout(access(state, { lockoutEnabled: true }))).toBe(true);
    }
  });

  it('keeps it for paid and internal orgs while the switch is off, and before the org has loaded', () => {
    expect(canStartCheckout(access('PAID'))).toBe(true);
    expect(canStartCheckout(access('INTERNAL'))).toBe(true);
    expect(canStartCheckout(null)).toBe(true);
  });
});

describe('hadPaidSubscription', () => {
  const sub = (overrides: Partial<OrgSubscriptionResponse>) =>
    ({ paddleSubscriptionId: null, subscriptionStatus: null, ...overrides }) as OrgSubscriptionResponse;

  it('is true only for a cancelled real Paddle subscription', () => {
    expect(hadPaidSubscription(sub({ paddleSubscriptionId: 'sub_1', subscriptionStatus: 'CANCELED' }))).toBe(true);
    expect(hadPaidSubscription(sub({ paddleSubscriptionId: 'sub_1', subscriptionStatus: 'ACTIVE' }))).toBe(false);
    expect(hadPaidSubscription(sub({}))).toBe(false);
    expect(hadPaidSubscription(null)).toBe(false);
  });
});
