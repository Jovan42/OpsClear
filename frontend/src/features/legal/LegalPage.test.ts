import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import '../../i18n';
import LegalPage, { type LegalKind } from './LegalPage';

// JOB-450: what a production build shows while the texts are a draft. The guard reports a
// draft in prod mode; the nav and footer need auth and theme context and aren't under test.
vi.mock('./legalDraft', () => ({ LEGAL_DRAFT: true, LEGAL_TEXT_HIDDEN: true }));
vi.mock('../../components/PublicNav', () => ({ default: () => null }));
vi.mock('./PublicFooter', () => ({ default: () => null }));

const render = (kind: LegalKind) =>
  renderToStaticMarkup(createElement(MemoryRouter, null, createElement(LegalPage, { kind })));

describe('LegalPage in a production build with draft texts', () => {
  it.each([
    ['terms', 'Terms of Service'],
    ['privacy', 'Privacy Policy'],
    ['refunds', 'Refund and cancellation policy'],
  ] as const)('/%s shows the "Being finalised" page, not the draft text', (kind, title) => {
    const html = render(kind);
    expect(html).toContain('data-testid="legal-coming-soon"');
    expect(html).toContain(title);
    expect(html).toContain('Being finalised');
    expect(html).toContain('support@opsclear.app');
    expect(html).not.toContain('[[');
    expect(html).not.toContain('legal-draft-banner');
    expect(html).not.toContain(`legal-${kind}"`);
  });
});
