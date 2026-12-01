// JOB-420: the Terms, Privacy Policy and Refund policy pages are public and linked from the
// landing footer, /features and /guide.
// JOB-450: Cypress runs against the dev server, where the draft text shows with its banner. A
// production build shows a "being finalised" page instead while the texts are a draft; that
// decision is unit-tested in src/features/legal/legalDraft.test.ts.

const PAGES = [
  { path: '/terms', link: 'Terms of Service', heading: 'Terms of Service', testId: 'legal-terms' },
  { path: '/privacy', link: 'Privacy Policy', heading: 'Privacy Policy', testId: 'legal-privacy' },
  { path: '/refunds', link: 'Refund policy', heading: 'Refund and cancellation policy', testId: 'legal-refunds' },
];

describe('Legal pages', () => {
  PAGES.forEach(({ path, heading, testId }) => {
    it(`${path} opens logged out with a date, the draft banner and the binding-language note`, () => {
      cy.viewport(375, 700);
      cy.visit(path);
      cy.contains('h1', heading).should('be.visible');
      cy.get(`[data-testid=${testId}]`).should('contain', 'Last updated:');
      cy.get('[data-testid=legal-draft-banner]').should('be.visible');
      cy.get('[data-testid=legal-binding-note]').should('contain', 'English version');
      cy.document().then((doc) => {
        expect(doc.documentElement.scrollWidth).to.be.at.most(doc.documentElement.clientWidth);
      });
    });
  });

  it('the landing footer links to all three pages', { tags: '@smoke' }, () => {
    cy.visit('/');
    PAGES.forEach(({ path, link }) => {
      cy.get('footer [data-testid=legal-links]').contains('a', link).should('have.attr', 'href', path);
    });
    cy.get('footer [data-testid=legal-links]').contains('a', 'Terms of Service').click();
    cy.location('pathname').should('eq', '/terms');
    cy.contains('h1', 'Terms of Service').should('be.visible');
    cy.get('[data-testid=legal-terms]').should('contain', 'free trial of 30 days');
  });

  it('the Privacy Policy lists the sub-processors, the launch waitlist and the support address', () => {
    cy.visit('/privacy');
    ['DigitalOcean', 'Brevo', 'Sentry', 'Cloudflare', 'Paddle'].forEach((name) => {
      cy.get('[data-testid=legal-privacy]').contains('li', name).should('exist');
    });
    cy.get('[data-testid=legal-privacy]').should('contain', 'launch waitlist').and('contain', '6 months');
    cy.get('[data-testid=legal-privacy]').should('contain', 'support@opsclear.app').and('not.contain', '[[SUPPORT_EMAIL]]');
  });

  it('/features and /guide link to the pages', () => {
    cy.visit('/features');
    cy.get('footer [data-testid=legal-links]').contains('a', 'Privacy Policy').should('have.attr', 'href', '/privacy');
    cy.visit('/guide');
    cy.get('footer [data-testid=legal-links]').contains('a', 'Refund policy').click();
    cy.location('pathname').should('eq', '/refunds');
  });

  it('shows the page in Serbian after switching language', () => {
    cy.visit('/terms');
    cy.get('nav').contains('button', 'EN').click();
    cy.contains('h1', 'Uslovi korišćenja').should('be.visible');
    cy.get('[data-testid=legal-binding-note]').should('contain', 'engleskom');
    cy.get('[data-testid=legal-terms]').should('contain', '30 dana').and('contain', 'preprodavca (Paddle)');
  });
});
