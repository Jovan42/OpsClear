import type { AddonCode, OrgAccessResponse, OrgSubscriptionResponse } from '../../types';
import { hasRealPaddleBilling } from './paddleBillingStatus';

type Access = OrgAccessResponse | null | undefined;
type Subscription = OrgSubscriptionResponse | null | undefined;

/**
 * Every add-on, reads and writes, without looking at the subscription: internal orgs, trial orgs, and locked orgs
 * while the lock-out switch is off (ADR-0067 and its amendment). Mirrors the `INTERNAL`, `TRIAL` and `LOCKED`
 * branches of the backend's `AddonAccessChecker`.
 */
function hasEveryAddon(access: Access, subscription: Subscription): boolean {
  if (subscription?.internal) return true;
  if (!access) return false;
  if (access.state === 'INTERNAL' || access.state === 'TRIAL') return true;
  return access.state === 'LOCKED' && !access.lockoutEnabled;
}

/**
 * Whether the org can use `key` at all (reads and the UI), mirroring the backend's
 * `AddonAccessChecker.hasAddonAccess`. Internal and trial orgs always can, and so can a
 * locked org while the lock-out switch is off (ADR-0067). Otherwise every tier and add-on
 * has a real price (no free plan), so selecting one via the free picker only stages it:
 * access needs real, active Paddle billing with the add-on. A PAST_DUE subscription still
 * counts here; see `isAddonUsableForWrites`.
 */
export function hasAddonAccess(access: Access, subscription: Subscription, key: AddonCode): boolean {
  if (hasEveryAddon(access, subscription)) return true;
  if (!hasRealPaddleBilling(subscription)) return false;
  return subscription?.addons.some((a) => a.key === key) ?? false;
}

/**
 * Whether the org can use `key` for writes, mirroring the backend's
 * `AddonAccessChecker.isAddonUsableForWrites` (ADR-0044, ADR-0067): internal and trial
 * orgs always can (internal even when PAST_DUE), and so can a locked org while the
 * lock-out switch is off; otherwise real Paddle billing, the add-on, and a subscription
 * that isn't PAST_DUE. Use it where the backend applies the same rule, e.g. whether the
 * ADR-0052 completion approval gate can be turned on and is enforced.
 */
export function isAddonUsableForWrites(access: Access, subscription: Subscription, key: AddonCode): boolean {
  if (hasEveryAddon(access, subscription)) return true;
  return hasAddonAccess(access, subscription, key) && subscription?.subscriptionStatus !== 'PAST_DUE';
}
