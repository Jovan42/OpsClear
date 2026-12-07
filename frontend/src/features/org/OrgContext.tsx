import { createContext, useContext, useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import type { AddonCode, OrgAccessResponse, OrgSubscriptionResponse, OrganisationResponse } from '../../types';
import { hasAddonAccess, isAddonUsableForWrites as addonUsableForWrites } from './addonAccess';
import { setSentryOrg } from '../../sentry';

export interface OrgState {
  org: OrganisationResponse | null;
  subscription: OrgSubscriptionResponse | null;
  hasAddon: (key: AddonCode) => boolean;
  /** `hasAddon`, but also false while the subscription is PAST_DUE (internal and trial
   *  orgs excepted). Mirrors the backend's `AddonAccessChecker.isAddonUsableForWrites`. */
  isAddonUsableForWrites: (key: AddonCode) => boolean;
  setOrg: (org: OrganisationResponse) => void;
  setSubscription: (sub: OrgSubscriptionResponse | null) => void;
  clearOrg: () => void;
}

// Exported (not just useCurrentOrg()) so the /features interactive-demo infrastructure
// can locally override it within a demo's subtree — the demo simulates a fully-featured
// subscription (every addon unlocked) so prospects can explore the whole product before
// paying, regardless of what's actually purchased. See src/demo/mockOrgState.ts.
// eslint-disable-next-line react-refresh/only-export-components
export const OrgContext = createContext<OrgState>({
  org: null,
  subscription: null,
  hasAddon: () => false,
  isAddonUsableForWrites: () => false,
  setOrg: () => {},
  setSubscription: () => {},
  clearOrg: () => {},
});

export function OrgProvider({ children }: { children: ReactNode }) {
  const [org, setOrgState] = useState<OrganisationResponse | null>(null);
  const [subscription, setSubscriptionState] = useState<OrgSubscriptionResponse | null>(null);
  const orgId = org?.id ?? null;

  // ADR-0065: tag Sentry events with the org ID.
  useEffect(() => {
    setSentryOrg(orgId);
  }, [orgId]);

  function setOrg(next: OrganisationResponse) {
    setOrgState(next);
  }

  function setSubscription(next: OrgSubscriptionResponse | null) {
    setSubscriptionState(next);
  }

  // Internal and trial orgs get every add-on (ADR-0067). Otherwise every tier/add-on in
  // the catalog has a real price (no free plan) — selecting one via the free picker only
  // stages it (needed to compose what checkout will charge for), it doesn't grant access.
  // Access then requires real, active billing.
  function hasAddon(key: AddonCode): boolean {
    return hasAddonAccess(org?.access, subscription, key);
  }

  function isAddonUsableForWrites(key: AddonCode): boolean {
    return addonUsableForWrites(org?.access, subscription, key);
  }

  function clearOrg() {
    setOrgState(null);
    setSubscriptionState(null);
  }

  return (
    <OrgContext.Provider value={{ org, subscription, hasAddon, isAddonUsableForWrites, setOrg, setSubscription, clearOrg }}>
      {children}
    </OrgContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function useCurrentOrg(): OrgState {
  return useContext(OrgContext);
}

/** The caller's org access state (ADR-0067): trial, paid, internal or locked. Null until the org has loaded. */
// eslint-disable-next-line react-refresh/only-export-components
export function useOrgAccess(): OrgAccessResponse | null {
  return useContext(OrgContext).org?.access ?? null;
}
