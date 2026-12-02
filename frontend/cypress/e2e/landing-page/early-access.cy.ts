// ADR-0066 (JOB-442): the public /early-access page and the landing Sign up buttons while
// sign-up is closed. The sign-up itself hits the real backend; the backend's own rules
// (validation, codes, duplicates, honeypot) are covered by EmailSignupIntegrationTest.
//
// CI runs with sign-up open (OPSCLEAR_SIGNUP_OPEN defaults to true), so the closed state is a
// stubbed GET /api/public/signup here. The backend side of "closed" (403 on org creation) is
// covered by SignupClosedIntegrationTest.

import { uniqueEmail } from '../../support/orgApi';

const STATUS_URL = '**/api/public/signup';
const SIGNUPS_URL = '**/api/public/signups';

function deleteSignup(email: string) {
  cy.task('queryDb', { sql: 'DELETE FROM email_signups WHERE lower(email) = lower($1)', params: [email] });
}

function consentBox() {
  return cy.contains('label', 'Email me when OpsClear launches').find('input[type="checkbox"]');
}

describe('Early access page (/early-access)', () => {
  it('signs up with the code and campaign from the link and shows the thank-you', { tags: '@smoke' }, () => {
    const email = uniqueEmail('early-access');
    cy.intercept('POST', SIGNUPS_URL).as('signUp');

    cy.visit('/early-access?code=trial&utm_source=linkedin&utm_medium=social&utm_campaign=launch');
    cy.contains('h1', 'Join early access').should('be.visible');
    cy.contains('30 days free, no credit card needed.').should('be.visible');
    cy.get('#signup-code').should('have.value', 'trial');
    cy.contains('a', 'Privacy Policy').should('have.attr', 'href', '/privacy');

    cy.get('#signup-email').type(email);
    consentBox().check();
    cy.contains('button', 'Join early access').click();

    cy.wait('@signUp').then(({ request, response }) => {
      expect(response?.statusCode).to.eq(204);
      expect(request.body).to.deep.include({
        list: 'early-access',
        email,
        consent: true,
        locale: 'en',
        utmSource: 'linkedin',
        utmMedium: 'social',
        utmCampaign: 'launch',
        code: 'trial',
        website: '',
      });
    });
    cy.get('[data-testid="signup-thanks"]').should('contain.text', "Thanks! We'll email you when we launch.");
    cy.get('#signup-email').should('not.exist');

    cy.task('queryDb', {
      sql: 'SELECT code, utm_source FROM email_signups WHERE lower(email) = lower($1)',
      params: [email],
    }).should('deep.equal', [{ code: 'TRIAL', utm_source: 'linkedin' }]);
    deleteSignup(email);
  });

  it('shows "This code isn\'t valid" on the code field for an unknown code', () => {
    const email = uniqueEmail('early-access-code');
    cy.visit('/early-access?code=NOPE');
    cy.get('#signup-email').type(email);
    consentBox().check();
    cy.contains('button', 'Join early access').click();

    cy.get('[data-testid="signup-code-error"]').should('have.text', "This code isn't valid");
    cy.get('[data-testid="signup-thanks"]').should('not.exist');
    cy.get('[data-sonner-toast]').should('not.exist');
  });

  it('needs the consent box ticked and a valid email before sending anything', () => {
    cy.intercept('POST', SIGNUPS_URL, cy.spy().as('signUp'));
    cy.visit('/early-access');
    cy.get('#signup-email').type('not-an-email');
    cy.contains('button', 'Join early access').click();

    cy.contains('Enter a valid email address').should('be.visible');
    cy.contains('Tick the box so we can email you at launch').should('be.visible');
    cy.get('@signUp').should('not.have.been.called');
  });

  it('shows the rate-limit message on a 429', () => {
    cy.intercept('POST', SIGNUPS_URL, { statusCode: 429, body: { error: 'Too Many Requests' } });
    cy.visit('/early-access');
    cy.get('#signup-email').type(uniqueEmail('early-access-429'));
    consentBox().check();
    cy.contains('button', 'Join early access').click();

    cy.get('[role="alert"]').should('contain.text', 'Too many attempts. Wait a minute and try again.');
    cy.get('[data-testid="signup-thanks"]').should('not.exist');
  });

  it('works at phone width', () => {
    cy.viewport(375, 740);
    cy.visit('/early-access');
    cy.contains('h1', 'Join early access').should('be.visible');
    cy.contains('button', 'Join early access').should('be.visible');
    cy.document().then((doc) => {
      expect(doc.documentElement.scrollWidth).to.be.at.most(doc.documentElement.clientWidth);
    });
  });
});

// JOB-472: a Serbian ad links to /early-access?lang=sr&utm_campaign=…, so the page opens in
// Serbian and the sign-up carries locale "sr" with the campaign. Only anonymous visitors take the
// link's language (the logged-in rule is unit tested in preferencesSync.test.ts).
describe('Early access page language from the link (?lang=)', () => {
  it('opens in Serbian with ?lang=sr and signs up with locale "sr" and the campaign', () => {
    const email = uniqueEmail('early-access-sr');
    cy.intercept('POST', SIGNUPS_URL).as('signUp');

    cy.visit('/early-access?lang=sr&utm_campaign=test-sr');
    cy.contains('h1', 'Prijavite se za rani pristup').should('be.visible');
    cy.get('html').should('have.attr', 'lang', 'sr');
    cy.get('nav').contains('button', 'SR').should('be.visible');
    // lang is applied and removed; the campaign stays in the URL
    cy.location('search').should('eq', '?utm_campaign=test-sr');

    cy.get('#signup-email').type(email);
    cy.contains('label', 'Pošaljite mi email kada se OpsClear pokrene').find('input[type="checkbox"]').check();
    cy.contains('button', 'Prijavi se za rani pristup').click();

    cy.wait('@signUp').then(({ request, response }) => {
      expect(response?.statusCode).to.eq(204);
      expect(request.body).to.deep.include({ email, locale: 'sr', utmCampaign: 'test-sr' });
    });
    cy.get('[data-testid="signup-thanks"]').should('contain.text', 'Hvala!');
    deleteSignup(email);

    // The language sticks on the other public pages, without ?lang.
    cy.visit('/');
    cy.get('html').should('have.attr', 'lang', 'sr');
    cy.get('[data-testid="public-nav-features"]').should('have.text', 'Funkcije');

    // Switching to EN sticks across a reload, since lang is no longer in the URL.
    cy.get('nav').contains('button', 'SR').click();
    cy.get('[data-testid="public-nav-features"]').should('have.text', 'Features');
    cy.reload();
    cy.get('html').should('have.attr', 'lang', 'en');
    cy.get('[data-testid="public-nav-features"]').should('have.text', 'Features');
  });

  it('stays English with an unknown ?lang=xx', () => {
    cy.visit('/early-access?lang=xx&utm_campaign=test-xx');
    cy.contains('h1', 'Join early access').should('be.visible');
    cy.get('html').should('have.attr', 'lang', 'en');
    cy.location('search').should('eq', '?utm_campaign=test-xx');
  });
});

describe('Landing Sign up buttons by sign-up status', () => {
  // JOB-464: closed, nothing promises "no credit card" or "start now", since nobody can start yet.
  it('with sign-up closed, both landing buttons read "Join early access", the texts say the trial comes at launch, and the buttons go to /early-access', () => {
    cy.intercept('GET', STATUS_URL, { body: { open: false } }).as('status');
    cy.visit('/');
    cy.wait('@status');

    cy.contains('button', 'Start your free trial').should('not.exist');
    cy.get('[data-testid="signup-cta-hint"]').should('have.text', 'Opening soon. Get a 30-day free trial when we launch.');
    cy.contains('h2', 'Be first to see your whole day on one screen').should('be.visible');
    cy.contains("Leave your email and we'll let you know the day we open, with 30 days free.").should('be.visible');
    cy.contains(/no credit card/i).should('not.exist');
    cy.get('[data-testid="join-early-access-link"]').should('have.length', 2);
    cy.get('[data-testid="join-early-access-link"]').first().should('have.text', 'Join early access').click();
    cy.location('pathname').should('eq', '/early-access');
    cy.contains('h1', 'Join early access').should('be.visible');
  });

  it('with sign-up closed, the Features page button reads "Join early access" and goes to /early-access', () => {
    cy.intercept('GET', STATUS_URL, { body: { open: false } }).as('status');
    cy.visit('/features');
    cy.wait('@status');

    cy.get('[data-testid="signup-cta-hint"]').should('have.text', 'Opening soon. Get a 30-day free trial when we launch.');
    cy.get('[data-testid="join-early-access-link"]').should('have.text', 'Join early access').click();
    cy.location('pathname').should('eq', '/early-access');
  });

  it('with sign-up open, both landing buttons read "Start your free trial" with the open texts', () => {
    cy.intercept('GET', STATUS_URL, { body: { open: true } }).as('status');
    cy.visit('/');
    cy.wait('@status');

    cy.get('button').filter(':contains("Start your free trial")').should('have.length', 2);
    cy.get('[data-testid="signup-cta-hint"]').should('have.text', '30 days free. No credit card.');
    cy.contains('h2', 'See your whole day on one screen').should('be.visible');
    cy.contains('30 days free, no credit card, set up in minutes.').should('be.visible');
    cy.get('[data-testid="join-early-access-link"]').should('not.exist');
  });

  it('with sign-up open, the Features page button reads "Start your free trial"', () => {
    cy.intercept('GET', STATUS_URL, { body: { open: true } }).as('status');
    cy.visit('/features');
    cy.wait('@status');

    cy.contains('button', 'Start your free trial').should('be.visible');
    cy.get('[data-testid="signup-cta-hint"]').should('have.text', '30 days free. No credit card.');
  });
});

describe('Landing "How OpsClear helps" and the Features link (JOB-464)', () => {
  it('shows the four points and the header Features link opens /features, at phone width', () => {
    cy.viewport(375, 740);
    cy.visit('/');

    cy.get('[data-testid="landing-how-it-helps"]').within(() => {
      cy.contains('h2', 'How OpsClear helps').should('be.visible');
      cy.get('li').should('have.length', 4);
      cy.contains("Every job's status at a glance:").should('be.visible');
      cy.contains('Blockers out in the open:').should('be.visible');
      cy.contains('Approvals in one click:').should('be.visible');
      cy.contains('A notes trail you can trust:').should('be.visible');
    });
    cy.document().then((doc) => {
      expect(doc.documentElement.scrollWidth).to.be.at.most(doc.documentElement.clientWidth);
    });

    cy.get('[data-testid="public-nav-features"]').should('be.visible').and('have.text', 'Features').click();
    cy.location('pathname').should('eq', '/features');
    cy.contains('h1', 'Everything OpsClear can do').should('be.visible');
  });
});
