import { describe, expect, it } from 'vitest';
import type { OrgAccessResponse, OrgAccessState, OrgSubscriptionResponse } from '../../types';
import { hasAddonAccess, isAddonUsableForWrites } from './addonAccess';

function subscription(overrides: Partial<OrgSubscriptionResponse> = {}): OrgSubscriptionResponse {
  return {
    id: 'sub-1',
    billingCycle: 'MONTHLY',
    internal: false,
    updatedAt: '2026-11-01T00:00:00Z',
    tier: {} as OrgSubscriptionResponse['tier'],
    addons: [],
    totalMonthly: 0,
    paddleSubscriptionId: null,
    subscriptionStatus: null,
    paddleScheduledCancellationAt: null,
    pendingTierId: null,
    pendingAddonIds: [],
    ...overrides,
  } as OrgSubscriptionResponse;
}

const approvals = [{ id: 'a-1', key: 'APPROVALS', name: 'Approvals', priceMonthly: 5, priceAnnual: 50, available: true }] as
  OrgSubscriptionResponse['addons'];
const realBilling = { paddleSubscriptionId: 'sub_123', subscriptionStatus: 'ACTIVE' as const };

function access(state: OrgAccessState, lockoutEnabled = false): OrgAccessResponse {
  return {
    state,
    trialEndsAt: '2026-12-20T10:00:00Z',
    maxMembers: 5,
    maxProjects: 3,
    memberCount: 1,
    pendingInviteCount: 0,
    activeProjectCount: 0,
    lockoutEnabled,
  };
}

describe('isAddonUsableForWrites', () => {
  it('is true for an internal org, without billing or the add-on', () => {
    expect(isAddonUsableForWrites(null, subscription({ internal: true }), 'APPROVALS')).toBe(true);
  });

  it('is true for an internal org even when PAST_DUE', () => {
    const sub = subscription({ internal: true, paddleSubscriptionId: 'sub_123', subscriptionStatus: 'PAST_DUE' });
    expect(isAddonUsableForWrites(null, sub, 'APPROVALS')).toBe(true);
  });

  it('is false without a subscription', () => {
    expect(isAddonUsableForWrites(null, null, 'APPROVALS')).toBe(false);
    expect(isAddonUsableForWrites(null, undefined, 'APPROVALS')).toBe(false);
  });

  it('is false when the add-on is only staged (no real billing)', () => {
    expect(isAddonUsableForWrites(null, subscription({ addons: approvals }), 'APPROVALS')).toBe(false);
  });

  it('is false with real billing but without the add-on', () => {
    expect(isAddonUsableForWrites(null, subscription({ ...realBilling }), 'APPROVALS')).toBe(false);
  });

  it('is false with real billing and the add-on while PAST_DUE', () => {
    const sub = subscription({ ...realBilling, subscriptionStatus: 'PAST_DUE', addons: approvals });
    expect(isAddonUsableForWrites(null, sub, 'APPROVALS')).toBe(false);
  });

  it('is false when the subscription is CANCELED', () => {
    const sub = subscription({ ...realBilling, subscriptionStatus: 'CANCELED', addons: approvals });
    expect(isAddonUsableForWrites(null, sub, 'APPROVALS')).toBe(false);
  });

  it('is true with real, active billing and the add-on', () => {
    expect(isAddonUsableForWrites(null, subscription({ ...realBilling, addons: approvals }), 'APPROVALS')).toBe(true);
  });
});

describe('hasAddonAccess', () => {
  it('still grants access while PAST_DUE (reads stay available)', () => {
    const sub = subscription({ ...realBilling, subscriptionStatus: 'PAST_DUE', addons: approvals });
    expect(hasAddonAccess(null, sub, 'APPROVALS')).toBe(true);
  });

  it('denies a staged-only add-on', () => {
    expect(hasAddonAccess(null, subscription({ addons: approvals }), 'APPROVALS')).toBe(false);
  });
});

// ADR-0067: the access state from the org response, checked before the subscription.
describe('add-on access by org access state', () => {
  it.each([
    ['a trial, with no subscription at all', access('TRIAL'), null],
    ['a trial, with only a staged add-on', access('TRIAL'), subscription({ addons: approvals })],
    ['a trial while the lock-out switch is on', access('TRIAL', true), null],
    ['an internal org, with no subscription loaded yet', access('INTERNAL'), null],
    ['a locked org while the lock-out switch is off', access('LOCKED'), null],
  ])('grants reads and writes to %s', (_label, orgAccess, sub) => {
    expect(hasAddonAccess(orgAccess, sub, 'APPROVALS')).toBe(true);
    expect(isAddonUsableForWrites(orgAccess, sub, 'APPROVALS')).toBe(true);
  });

  it('denies a locked org while the lock-out switch is on, even with a staged add-on', () => {
    const sub = subscription({ addons: approvals });
    expect(hasAddonAccess(access('LOCKED', true), sub, 'APPROVALS')).toBe(false);
    expect(isAddonUsableForWrites(access('LOCKED', true), sub, 'APPROVALS')).toBe(false);
  });

  it('follows the subscription for a paid org: the add-on is needed, and writes stop while PAST_DUE', () => {
    expect(hasAddonAccess(access('PAID'), subscription({ ...realBilling }), 'APPROVALS')).toBe(false);
    expect(hasAddonAccess(access('PAID'), subscription({ ...realBilling, addons: approvals }), 'APPROVALS')).toBe(true);
    const pastDue = subscription({ ...realBilling, subscriptionStatus: 'PAST_DUE', addons: approvals });
    expect(hasAddonAccess(access('PAID'), pastDue, 'APPROVALS')).toBe(true);
    expect(isAddonUsableForWrites(access('PAID'), pastDue, 'APPROVALS')).toBe(false);
  });
});
