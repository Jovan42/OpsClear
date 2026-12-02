import type { OrgAccessResponse, OrgSubscriptionResponse, OrganisationResponse } from '../../types';

const DAY_MS = 86_400_000;

/** Admins and members see the trial banner only in this many last days (ADR-0067, Decision 8). */
export const TRIAL_ENDING_SOON_DAYS = 3;

/**
 * Whole days left in the trial, rounded up (ADR-0067): 2 days and 1 hour left is 3 days, and the last hours of a
 * trial are 1 day. 0 once it has ended. `now` is the viewer's clock, so the count changes at the trial's own end time
 * of day, wherever the viewer is.
 */
export function trialDaysLeft(trialEndsAt: string, now: Date = new Date()): number {
  const msLeft = new Date(trialEndsAt).getTime() - now.getTime();
  if (Number.isNaN(msLeft) || msLeft <= 0) return 0;
  return Math.ceil(msLeft / DAY_MS);
}

/**
 * The org's one Owner is its creator: the Owner role can't be assigned, changed or removed.
 * Known gap: the V011 backfill "Default" org has `created_by` NULL, so nobody there counts as the Owner (they'd get
 * the member paywall). Only that legacy org is affected; check it before turning the lock-out switch on.
 */
export function isOrgOwner(org: Pick<OrganisationResponse, 'createdBy'> | null | undefined, userId: string | null) {
  return !!org && !!userId && org.createdBy === userId;
}

/**
 * The paywall replaces every app page (ADR-0067, Decision 6) only when the org is locked and the lock-out switch is
 * on. While it's off, a locked org keeps working and sees the "trial ended" banner instead.
 */
export function isPaywalled(access: OrgAccessResponse | null | undefined): boolean {
  return access?.state === 'LOCKED' && access.lockoutEnabled;
}

/**
 * Whether org settings may offer the plan picker and Paddle checkout. Not for a trial or locked org while the
 * lock-out switch is off: Paddle isn't live yet (ADR-0068), so they're told to contact us instead. Paid and internal
 * orgs keep the picker (plan changes, add-ons), and with the switch on everyone does.
 */
export function canStartCheckout(access: OrgAccessResponse | null | undefined): boolean {
  if (!access || access.lockoutEnabled) return true;
  return access.state !== 'TRIAL' && access.state !== 'LOCKED';
}

/**
 * A locked org that paid before: its Paddle subscription was cancelled and has run out. "Your trial has ended" would
 * be the wrong words for it. The access state can't tell, but the subscription can.
 */
export function hadPaidSubscription(subscription: OrgSubscriptionResponse | null | undefined): boolean {
  return !!subscription?.paddleSubscriptionId && subscription.subscriptionStatus === 'CANCELED';
}

/**
 * What the app-wide trial banner shows (ADR-0067, Decision 8), or null for none.
 * - `trial`: the Owner, for the whole trial, with a way to subscribe. While the lock-out switch is off (Paddle isn't
 *   live) that's "contact us", not Subscribe (`contactUs`).
 * - `trialEndingSoon`: admins and members, in the last {@link TRIAL_ENDING_SOON_DAYS} days.
 * - `trialEnded`: everyone in a locked org while the lock-out switch is off. With it on, the paywall shows instead.
 * - `subscriptionEnded`: the same, for a locked org whose paid subscription was cancelled (`hadPaidSubscription`).
 * - Paid and internal orgs never see one.
 */
export type TrialBanner =
  | { kind: 'trial'; days: number; contactUs: boolean }
  | { kind: 'trialEndingSoon'; days: number }
  | { kind: 'trialEnded' }
  | { kind: 'subscriptionEnded' };

export function trialBanner(
  access: OrgAccessResponse | null | undefined,
  isOwner: boolean,
  now: Date = new Date(),
  paidBefore = false,
): TrialBanner | null {
  if (!access) return null;
  if (access.state === 'LOCKED') {
    if (access.lockoutEnabled) return null;
    return { kind: paidBefore ? 'subscriptionEnded' : 'trialEnded' };
  }
  if (access.state !== 'TRIAL' || !access.trialEndsAt) return null;
  // The backend still says TRIAL for a moment after the end time: show at least 1 day until it catches up.
  const days = Math.max(1, trialDaysLeft(access.trialEndsAt, now));
  if (isOwner) return { kind: 'trial', days, contactUs: !access.lockoutEnabled };
  return days <= TRIAL_ENDING_SOON_DAYS ? { kind: 'trialEndingSoon', days } : null;
}
