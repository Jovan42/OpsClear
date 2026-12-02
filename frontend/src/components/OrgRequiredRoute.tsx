import { Navigate, Outlet, useLocation } from 'react-router-dom';
import { useMyOrg } from '../features/org/useOrganisation';
import { useOrgSubscription } from '../features/org/useSubscription';
import PaywallPage from '../features/org/PaywallPage';
import { isPaywalled } from '../features/org/trialAccess';

/** Pages a locked org can still open (ADR-0067): personal settings. Logout is in the user menu and on the paywall. */
const PAYWALL_EXEMPT_PATHS = new Set(['/settings']);

/**
 * Every app page needs an org: without one the user goes to onboarding. A new org starts a trial with every add-on
 * (ADR-0067), so there's no subscription wall. A locked org sees the paywall instead of the page while the lock-out
 * switch is on; while it's off the app keeps working and the trial banner says the trial has ended.
 */
export default function OrgRequiredRoute() {
  const { pathname } = useLocation();
  const { data: org, isLoading: orgLoading } = useMyOrg();
  // Waited for so add-on gated pages don't flash an upgrade card before the subscription is known
  const { isLoading: subLoading } = useOrgSubscription(org?.id ?? null);

  if (orgLoading || (org && subLoading)) return null;
  if (org === null) return <Navigate to="/onboarding" replace />;
  if (isPaywalled(org?.access) && !PAYWALL_EXEMPT_PATHS.has(pathname)) return <PaywallPage />;
  return <Outlet />;
}
