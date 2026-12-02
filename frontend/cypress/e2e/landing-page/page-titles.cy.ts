// JOB-469: the public pages set the same browser title at runtime as the static head the build
// writes for them (seo/pages.ts), so a page reached by an in-app link doesn't keep the previous
// page's title. The static files, sitemap and nginx headers are checked on the built image (see
// the PR) and unit-tested in seo/*.test.ts; Cypress runs against the dev server.

const TITLES = [
  { path: '/', title: 'Job status tracking for small teams · OpsClear' },
  { path: '/features', title: 'Features · OpsClear' },
  { path: '/early-access', title: 'Join early access · OpsClear' },
  { path: '/terms', title: 'Terms of Service · OpsClear' },
  { path: '/privacy', title: 'Privacy Policy · OpsClear' },
  { path: '/refunds', title: 'Refund and cancellation policy · OpsClear' },
];

describe('Public page titles', () => {
  it('each public page sets its own title', () => {
    TITLES.forEach(({ path, title }) => {
      cy.visit(path);
      cy.title().should('eq', title);
    });
  });

  it('the title follows in-app navigation between public pages', { tags: '@smoke' }, () => {
    cy.visit('/features');
    cy.title().should('eq', 'Features · OpsClear');

    cy.contains('a', 'Terms of Service').click();
    cy.location('pathname').should('eq', '/terms');
    cy.title().should('eq', 'Terms of Service · OpsClear');

    cy.contains('a', 'Back to home').click();
    cy.location('pathname').should('eq', '/');
    cy.title().should('eq', 'Job status tracking for small teams · OpsClear');
  });
});
