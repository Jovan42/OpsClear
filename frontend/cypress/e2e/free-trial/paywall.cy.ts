// ADR-0067 (JOB-448): the paywall a locked org sees once the lock-out switch is on. CI and prod at
// launch run with the switch off (ADR-0068), and it's a backend setting that can't change per test,
// so these tests lock the org for real (trial end in the past) and turn the switch on only in the
// org response the frontend reads (`access.lockoutEnabled`), which is what decides the paywall.
// The backend's own 402s with the switch on are covered by OrgLockoutIntegrationTest.

import { addMember, createOrgAs, uniqueEmail, uniqueSlug, userIdFor } from '../../support/orgApi';

const lockOrg = (orgId: string) =>
  cy.task('queryDb', {
    sql: "UPDATE organisations SET trial_ends_at = now() - interval '1 day' WHERE id = $1",
    params: [orgId],
  });

/** Reports the lock-out switch as on in every org response, as the backend would with it on. */
const switchLockoutOn = () =>
  cy.intercept('GET', '**/api/organisations/mine', (req) => {
    req.continue((res) => {
      if (res.body?.access) res.body.access.lockoutEnabled = true;
    });
  });

describe('Paywall for a locked org (lock-out switch on)', () => {
  it('gives the owner the plan picker, and a member "ask the owner" with Log out', { tags: '@smoke' }, () => {
    const ownerEmail = uniqueEmail('paywall-owner');
    const memberEmail = uniqueEmail('paywall-member');
    cy.createKeycloakUser(ownerEmail, 'Frank', 'Hale');
    cy.createKeycloakUser(memberEmail, 'Grace', 'Lin');
    createOrgAs(ownerEmail, 'Northwind Joinery', uniqueSlug()).then((orgId) => {
      userIdFor(memberEmail).then((memberId) => addMember(orgId, ownerEmail, memberId, 'MEMBER'));
      lockOrg(orgId);
      switchLockoutOn();

      cy.loginAs(ownerEmail);
      cy.visit('/projects');
      cy.get('[data-testid="paywall-owner"]')
        .should('contain.text', 'Your trial has ended')
        .and('contain.text', 'Your data is safe. Choose a plan to continue.');
      cy.contains('Base plan').should('be.visible');
      cy.contains('button', 'Continue to payment').should('be.visible');
      cy.contains('h1', 'Projects').should('not.exist');
      cy.get('[data-testid="trial-banner"]').should('not.exist');

      // Every app page, not only the one it started on
      cy.visit('/org/members');
      cy.get('[data-testid="paywall-owner"]').should('be.visible');

      cy.loginAs(memberEmail);
      cy.visit('/projects');
      cy.get('[data-testid="paywall-member"]')
        .should('contain.text', "Your organisation's trial has ended")
        .and('contain.text', 'Ask Frank Hale to subscribe.');
      cy.contains('button', 'Log out').should('be.visible');
      cy.contains('Base plan').should('not.exist');
    });
    cy.deleteKeycloakUser(ownerEmail);
    cy.deleteKeycloakUser(memberEmail);
  });

  it('still opens personal settings when locked', () => {
    const email = uniqueEmail('paywall-settings');
    cy.createKeycloakUser(email, 'Grace', 'Lin');
    createOrgAs(email, 'Northwind Joinery', uniqueSlug()).then((orgId) => {
      lockOrg(orgId);
      switchLockoutOn();

      cy.loginAs(email);
      cy.visit('/settings');
      cy.get('select[aria-label="Date format"]').should('be.visible');
      cy.get('[data-testid^="paywall-"]').should('not.exist');
    });
    cy.deleteKeycloakUser(email);
  });

  it('shows the paywall without a reload when an API call answers 402 OrgLocked', () => {
    const email = uniqueEmail('paywall-402');
    cy.createKeycloakUser(email, 'Frank', 'Hale');
    createOrgAs(email, 'Northwind Joinery', uniqueSlug()).then((orgId) => {
      lockOrg(orgId);
      // The org loads before the switch "turns on"; the project list then gets the 402 a locked
      // org gets with the switch on, and the org is loaded again with the switch on.
      let locked = false;
      cy.intercept('GET', '**/api/organisations/mine', (req) => {
        req.continue((res) => {
          if (res.body?.access) res.body.access.lockoutEnabled = locked;
        });
      }).as('mine');
      cy.intercept('GET', '**/api/projects*', (req) => {
        locked = true;
        req.reply({ statusCode: 402, body: { error: 'OrgLocked', message: "Your organisation's trial has ended" } });
      }).as('projects');

      cy.loginAs(email);
      cy.visit('/projects');
      cy.wait('@projects');
      cy.get('[data-testid="paywall-owner"]').should('contain.text', 'Your trial has ended');
      cy.get('@mine.all').should('have.length.at.least', 2);
      // The paywall is the message: no error toast
      cy.contains("Your organisation's trial has ended").should('not.exist');
    });
    cy.deleteKeycloakUser(email);
  });
});
