// ADR-0067 (JOB-448): the trial banner and the trial line in the billing section, with the lock-out
// switch off, as in CI and on prod at launch (ADR-0068). A new org starts a 30-day trial with every
// add-on; an ended trial is reported LOCKED but not blocked, and the texts say "contact us" instead
// of "Subscribe". The paywall (switch on) is in paywall.cy.ts.

import { API, addMember, createOrgAs, createProjectAs, tokenFor, uniqueEmail, uniqueSlug, userIdFor } from '../../support/orgApi';

const setTrialEnd = (orgId: string, interval: string) =>
  cy.task('queryDb', {
    sql: `UPDATE organisations SET trial_ends_at = now() + $2::interval WHERE id = $1`,
    params: [orgId, interval],
  });

/** This spec covers the switch-off texts: fail clearly if the backend runs with it on. */
const expectLockoutOff = (email: string) =>
  tokenFor(email).then((token) =>
    cy
      .request({ url: `${API}/api/organisations/mine`, headers: { Authorization: `Bearer ${token}` } })
      .its('body.access.lockoutEnabled')
      .should('eq', false),
  );

describe('Free trial banner (lock-out switch off)', () => {
  it('shows the owner of a new org the days left and "contact us", and add-on pages work', { tags: '@smoke' }, () => {
    const email = uniqueEmail('trial-owner');
    cy.createKeycloakUser(email, 'Erin', 'Walsh');
    createOrgAs(email, 'Harbor Plumbing', uniqueSlug()).then(() => {
      expectLockoutOff(email);
      createProjectAs(email, 'Riverside Apartments Repiping').then((projectId) => {
        cy.loginAs(email);
        cy.visit('/projects');
        cy.get('[data-testid="trial-banner"]')
          .should('contain.text', 'Trial: 30 days left')
          .and('contain.text', 'Contact us at support@opsclear.app to subscribe.');
        cy.get('[data-testid="trial-banner"] a[href="/org/settings#billing"]').should('not.exist');
        cy.get('[data-testid="trial-banner"] a').should('have.attr', 'href', 'mailto:support@opsclear.app');

        // Every add-on during the trial: no upgrade card on a gated page, with no subscription at all
        cy.visit(`/projects/${projectId}/milestones`);
        cy.contains('button', '+ New Milestone').should('be.visible');
        cy.contains('is not included in your plan').should('not.exist');

        // The billing section says when the trial ends and to contact us. No plan picker or
        // checkout while the switch is off: Paddle isn't live (ADR-0068)
        cy.visit('/org/settings');
        cy.get('[data-testid="trial-billing-notice"]')
          .should('contain.text', 'Free trial, ends ')
          .and('contain.text', 'Contact us at support@opsclear.app to subscribe.');
        cy.contains('Base plan').should('not.exist');
        cy.contains('button', 'Continue to payment').should('not.exist');
      });
    });
    cy.deleteKeycloakUser(email);
  });

  it('shows a member nothing until the last 3 days, then when the trial ends', () => {
    const ownerEmail = uniqueEmail('trial-owner-2');
    const memberEmail = uniqueEmail('trial-member');
    cy.createKeycloakUser(ownerEmail, 'Erin', 'Walsh');
    cy.createKeycloakUser(memberEmail, 'Tom', 'Reyes');
    createOrgAs(ownerEmail, 'Harbor Plumbing', uniqueSlug()).then((orgId) => {
      userIdFor(memberEmail).then((memberId) => addMember(orgId, ownerEmail, memberId, 'MEMBER'));

      cy.loginAs(memberEmail);
      cy.visit('/projects');
      cy.contains('h1', 'Projects').should('be.visible');
      cy.get('[data-testid="trial-banner"]').should('not.exist');

      setTrialEnd(orgId, '2 days');
      cy.visit('/projects');
      cy.get('[data-testid="trial-banner"]').should('have.text', 'Trial ends in 2 days');
    });
    cy.deleteKeycloakUser(ownerEmail);
    cy.deleteKeycloakUser(memberEmail);
  });

  it('tells everyone the trial has ended, without a paywall, and the app keeps working (phone width)', () => {
    const ownerEmail = uniqueEmail('trial-ended-owner');
    const memberEmail = uniqueEmail('trial-ended-member');
    cy.createKeycloakUser(ownerEmail, 'Frank', 'Hale');
    cy.createKeycloakUser(memberEmail, 'Grace', 'Lin');
    cy.viewport('iphone-x');
    createOrgAs(ownerEmail, 'Northwind Joinery', uniqueSlug()).then((orgId) => {
      userIdFor(memberEmail).then((memberId) => addMember(orgId, ownerEmail, memberId, 'MEMBER'));
      setTrialEnd(orgId, '-1 day');
      expectLockoutOff(ownerEmail);

      for (const email of [ownerEmail, memberEmail]) {
        cy.loginAs(email);
        cy.visit('/projects');
        cy.get('[data-testid="trial-banner"]')
          .should('be.visible')
          .and('have.text', 'Your trial has ended. Contact support@opsclear.app to keep using OpsClear.');
        cy.contains('h1', 'Projects').should('be.visible');
        cy.get('[data-testid^="paywall-"]').should('not.exist');
      }
    });
    cy.deleteKeycloakUser(ownerEmail);
    cy.deleteKeycloakUser(memberEmail);
  });
});
