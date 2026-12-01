// ADR-0067 lock-out switch (JOB-448). CI runs the backend with it off, and it's a startup property, so a test
// can't flip it. The frontend decides from `access.lockoutEnabled` in the org response alone (the paywall, and the
// plan picker's checkout for trial and locked orgs), so this reports the switch as on there. Call it before
// cy.visit(). The backend's own behaviour with the switch on is covered by its integration tests.

/** Reports the lock-out switch as on in every caller's-org response: `/organisations/mine` and `/organisations/{id}`. */
export function reportLockoutOn() {
  return cy.intercept({ method: 'GET', url: /\/api\/organisations\/[^/?]+(\?.*)?$/ }, (req) => {
    req.continue((res) => {
      if (res.body?.access) res.body.access.lockoutEnabled = true;
    });
  });
}
