package com.opsclear.integration;

import io.sentry.Sentry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.aMapWithSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Health endpoint (Actuator on /api/health, ADR-0065)")
class HealthIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Test
    @DisplayName("GET /api/health returns 200 {\"status\":\"UP\"} without auth, with no components or details")
    void health_shouldReturnUpWithStatusOnly_withoutAuth() throws Exception {
        mockMvc.perform(get(ApiPaths.HEALTH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", aMapWithSize(1)))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
    }

    @Test
    @DisplayName("GET /api/health shows no components to an authenticated caller either")
    void health_shouldReturnStatusOnly_withJwt() throws Exception {
        mockMvc.perform(get(ApiPaths.HEALTH).with(anyUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", aMapWithSize(1)))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        ActuatorPaths.LINKS, ActuatorPaths.INFO, ActuatorPaths.ENV, ActuatorPaths.HEALTH_DB, ActuatorPaths.HEALTH_DISK
    })
    @DisplayName("No other Actuator endpoint or health component is served over HTTP")
    void otherActuatorEndpoints_shouldNotBeMapped(String path) throws Exception {
        mockMvc.perform(get(path).with(anyUser()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Sentry stays off when no DSN is configured (dev, tests, CI)")
    void sentry_shouldBeDisabled_withoutDsn() {
        assertThat(Sentry.isEnabled()).isFalse();
    }

    // A fresh user per request: the user sync stores it, and a fixed email would clash with the previous one.
    private static JwtRequestPostProcessor anyUser() {
        UUID id = UUID.randomUUID();
        return jwt().jwt(j -> j.subject(id.toString()).claim("email", "health-" + id + "@example.com"));
    }
}
