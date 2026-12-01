import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import '../../i18n';
import type { OrgAccessResponse, OrgAccessState } from '../../types';
import OrgBillingPlan from './OrgBillingPlan';

// The picker's own queries and checkout aren't under test: only whether it's offered.
vi.mock('./SubscriptionSection', () => ({
  default: () => createElement('div', { 'data-testid': 'plan-picker' }, 'Continue to payment'),
}));
vi.mock('../../hooks/usePreferences', () => ({
  usePreferences: () => ({ prefs: { dateFormat: 'AUTO', locale: 'en' } }),
}));

function access(
  state: OrgAccessState,
  lockoutEnabled: boolean,
  trialEndsAt: string | null = '2026-12-20T10:00:00Z',
): OrgAccessResponse {
  return {
    state,
    trialEndsAt,
    maxMembers: 5,
    maxProjects: 3,
    memberCount: 1,
    pendingInviteCount: 0,
    activeProjectCount: 0,
    lockoutEnabled,
  };
}

const render = (orgAccess: OrgAccessResponse, paidBefore = false) =>
  renderToStaticMarkup(createElement(OrgBillingPlan, { orgId: 'org-1', access: orgAccess, paidBefore }));

// ADR-0068: no checkout while Paddle isn't live (lock-out off).
describe('OrgBillingPlan', () => {
  it.each(['TRIAL', 'LOCKED'] as const)(
    'hides the checkout from a %s org while the lock-out switch is off, and says to contact us',
    (state) => {
      const html = render(access(state, false));
      expect(html).not.toContain('plan-picker');
      expect(html).not.toContain('Continue to payment');
      expect(html).toContain('Contact us at');
      expect(html).toContain('href="mailto:support@opsclear.app"');
    },
  );

  it('shows the trial end date above the contact line during the trial', () => {
    expect(render(access('TRIAL', false))).toContain('Free trial, ends 20 Dec 2026');
  });

  it('says the subscription ended for a locked org that paid before', () => {
    const html = render(access('LOCKED', false, null), true);
    expect(html).toContain('Your subscription has ended.');
    expect(html).not.toContain('plan-picker');
  });

  it.each(['TRIAL', 'LOCKED'] as const)('shows the checkout to a %s org once the lock-out switch is on', (state) => {
    const html = render(access(state, true));
    expect(html).toContain('plan-picker');
    expect(html).not.toContain('Contact us at');
  });

  it.each(['PAID', 'INTERNAL'] as const)('keeps the picker for a %s org while the switch is off, with no notice', (state) => {
    const html = render(access(state, false));
    expect(html).toContain('plan-picker');
    expect(html).not.toContain('trial-billing-notice');
  });
});
