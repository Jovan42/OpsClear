package com.opsclear.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.aMapWithSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The database indicator reporting DOWN makes {@code /api/health} a 503, which is what the Docker healthcheck, nginx
 * and the uptime check react to (ADR-0065). A bean named {@code dbHealthIndicator} replaces the auto-configured
 * database check, which backs off when it exists.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(HealthDownIntegrationTest.DatabaseDownConfig.class)
@DisplayName("Health endpoint when the database is down (ADR-0065)")
class HealthDownIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @TestConfiguration
    static class DatabaseDownConfig {

        @Bean
        HealthIndicator dbHealthIndicator() {
            return () -> Health.down().withDetail("error", "Connection refused").build();
        }
    }

    @Test
    @DisplayName("GET /api/health returns 503 {\"status\":\"DOWN\"} without details when the DB check fails")
    void health_shouldReturn503Down_whenDatabaseIsDown() throws Exception {
        mockMvc.perform(get(ApiPaths.HEALTH))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$", aMapWithSize(1)))
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
    }
}
