package com.opsclear.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every {@link PlanLimitIntegrationTest} test with the lock-out switch on: trial orgs can pay then, so their messages
 * say subscribe or upgrade again (ADR-0068). Paid and internal orgs behave the same with either switch value.
 */
@TestPropertySource(properties = "opsclear.lockout.enabled=true")
@DisplayName("Member and project caps (ADR-0067), lock-out switch on")
class PlanLimitLockoutOnIntegrationTest extends PlanLimitIntegrationTest {

    @Override
    protected String trialMembers() {
        return "Your trial allows 5 members. Subscribe to add more.";
    }

    @Override
    protected String trialProjects() {
        return "Your trial allows 3 active projects. Upgrade or complete a project.";
    }

    @Override
    protected String trialOrgFull() {
        return "This organisation is full. Ask the owner to upgrade.";
    }

    // Replaces the switch-off test of the same name: with the switch on, an expired trial is locked out before any cap
    @Test
    @Override
    @DisplayName("Expired trial, switch on: the invite gets 402 OrgLocked, not a cap message")
    void locked_invite_shouldUseTrialCaps() throws Exception {
        givenOrg(Instant.now().minus(Duration.ofDays(1)));
        givenMembers(4);

        sendInvite("new@test.com")
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.error").value("OrgLocked"));
    }
}
