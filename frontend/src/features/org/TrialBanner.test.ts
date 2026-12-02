import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it } from 'vitest';
import i18n from '../../i18n';
import { TrialBannerView } from './TrialBanner';
import type { TrialBanner } from './trialAccess';

const render = (banner: TrialBanner) =>
  renderToStaticMarkup(createElement(MemoryRouter, null, createElement(TrialBannerView, { banner })));

afterEach(() => i18n.changeLanguage('en'));

// ADR-0067 and its lock-out switch amendment: the texts say "contact us" while the switch is off.
describe('TrialBannerView', () => {
  it('shows the Owner the days left and "contact us", with no Subscribe link, while the lock-out switch is off', () => {
    const html = render({ kind: 'trial', days: 12, contactUs: true });
    expect(html).toContain('Trial: 12 days left');
    expect(html).toContain('Contact us at');
    expect(html).toContain('href="mailto:support@opsclear.app"');
    expect(html).not.toContain('Subscribe');
    expect(html).not.toContain('/org/settings');
  });

  it('shows the Owner a Subscribe link to the billing section once the lock-out switch is on', () => {
    const html = render({ kind: 'trial', days: 1, contactUs: false });
    expect(html).toContain('Trial: 1 day left');
    expect(html).toContain('href="/org/settings#billing"');
    expect(html).toContain('>Subscribe</a>');
    expect(html).not.toContain('support@opsclear.app');
  });

  it('shows admins and members when the trial ends', () => {
    expect(render({ kind: 'trialEndingSoon', days: 2 })).toContain('Trial ends in 2 days');
    expect(render({ kind: 'trialEndingSoon', days: 1 })).toContain('Trial ends in 1 day');
  });

  it('tells everyone the trial has ended and to contact us', () => {
    const html = render({ kind: 'trialEnded' });
    expect(html).toContain('Your trial has ended. Contact ');
    expect(html).toContain('href="mailto:support@opsclear.app"');
    expect(html).toContain('to keep using OpsClear.');
  });

  it('tells an org that paid before that its subscription has ended', () => {
    const html = render({ kind: 'subscriptionEnded' });
    expect(html).toContain('Your subscription has ended. Contact ');
    expect(html).not.toContain('Your trial');
  });

  it('is translated to Serbian, with Serbian plurals', async () => {
    await i18n.changeLanguage('sr');
    expect(render({ kind: 'trial', days: 1, contactUs: true })).toContain('Probni period: još 1 dan');
    expect(render({ kind: 'trial', days: 3, contactUs: true })).toContain('Probni period: još 3 dana');
    expect(render({ kind: 'trial', days: 3, contactUs: true })).toContain('Za pretplatu nam pišite na');
    expect(render({ kind: 'trialEndingSoon', days: 2 })).toContain('Probni period ističe za 2 dana');
    expect(render({ kind: 'trialEnded' })).toContain('Vaš probni period je istekao.');
  });
});
