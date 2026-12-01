import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import '../../i18n';
import { PaywallView } from './PaywallPage';

// The plan picker and Paddle checkout are the org settings section, reused as is; its queries aren't under test.
vi.mock('./SubscriptionSection', () => ({
  default: ({ orgId }: { orgId: string }) => createElement('div', { 'data-testid': 'plan-picker', 'data-org': orgId }),
}));
vi.mock('../../auth/keycloak', () => ({ default: { logout: vi.fn() } }));

const render = (props: { isOwner: boolean; ownerName: string | null }) =>
  renderToStaticMarkup(createElement(MemoryRouter, null, createElement(PaywallView, { orgId: 'org-1', ...props })));

// ADR-0067, Decision 6: shown only while the org is locked and the lock-out switch is on (see isPaywalled).
describe('PaywallView', () => {
  it('gives the Owner the plan picker and checkout', () => {
    const html = render({ isOwner: true, ownerName: 'Frank Hale' });
    expect(html).toContain('Your trial has ended');
    expect(html).toContain('Your data is safe. Choose a plan to continue.');
    expect(html).toContain('data-testid="plan-picker" data-org="org-1"');
    expect(html).not.toContain('Ask ');
  });

  it('tells a member to ask the Owner by name, with Log out and no plan picker', () => {
    const html = render({ isOwner: false, ownerName: 'Frank Hale' });
    expect(html).toContain("Your organisation&#x27;s trial has ended");
    expect(html).toMatch(/Ask <span[^>]*>Frank Hale<\/span> to subscribe\./);
    expect(html).toContain('Log out');
    expect(html).toContain('href="/settings"');
    expect(html).not.toContain('plan-picker');
  });

  it('asks a member to ask the organisation owner when the name is unknown', () => {
    expect(render({ isOwner: false, ownerName: null })).toContain('Ask your organisation owner to subscribe.');
  });
});
