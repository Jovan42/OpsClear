package com.opsclear.integration;

import com.opsclear.exception.NotFoundException;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.UserModel;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.ProjectMemberRepository;
import com.opsclear.repository.ProjectRepository;
import com.opsclear.repository.UserRepository;
import com.opsclear.service.ProjectService;
import io.sentry.Hint;
import io.sentry.ISerializer;
import io.sentry.ITransportFactory;
import io.sentry.Sentry;
import io.sentry.SentryEnvelope;
import io.sentry.SentryEnvelopeItem;
import io.sentry.SentryEvent;
import io.sentry.SentryItemType;
import io.sentry.protocol.SentryException;
import io.sentry.transport.ITransport;
import io.sentry.transport.RateLimiter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sentry switched on (a fake DSN) with an in-memory transport, so the events the app would send can be inspected
 * without any network or Sentry account (ADR-0065). Sentry is global, so the class closes it afterwards and its
 * context isn't reused.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "sentry.dsn=https://public@sentry.invalid/1",
        "sentry.environment=test",
        "sentry.release=abc1234"
})
@Import(SentryReportingIntegrationTest.CapturingTransportConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Sentry error reporting (ADR-0065)")
class SentryReportingIntegrationTest {

    private static final List<SentryEnvelope> ENVELOPES = new CopyOnWriteArrayList<>();
    private static volatile ISerializer serializer;

    @Autowired private MockMvc mockMvc;
    @MockitoBean private ProjectService projectService;
    @Autowired private ProjectMemberRepository projectMemberRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private UserRepository userRepository;

    private UUID callerId;
    private UUID orgId;

    @TestConfiguration
    static class CapturingTransportConfig {

        @Bean
        ITransportFactory capturingTransportFactory() {
            return (options, requestDetails) -> {
                serializer = options.getSerializer();
                return new CapturingTransport();
            };
        }
    }

    @BeforeEach
    void setUp() {
        projectMemberRepository.deleteAll();
        projectRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();

        callerId = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(callerId).email("reporter@example.com").name("Reporter").build());
        OrganisationModel org = organisationRepository.save(
                OrganisationModel.builder().name("Sentry Org").slug("SEN").createdBy(callerId).build());
        organisationRepository.saveMember(org.getId(), callerId, OrganisationRole.OWNER);
        orgId = org.getId();
        ENVELOPES.clear();
    }

    @AfterAll
    static void closeSentry() {
        Sentry.close();
        ENVELOPES.clear();
    }

    @Test
    @DisplayName("A 500 is reported once, with release and environment, the user ID and org_id only, and no secrets")
    // An Authorization or X-Api-Key header would be authenticated (and rejected) before the controller runs, so their
    // removal is covered by SentryEventScrubberTest. Cookie and the query string reach the event here.
    void unexpectedError_shouldBeReportedScrubbed() throws Exception {
        when(projectService.getProjectsForMember(any(), any())).thenThrow(new IllegalStateException("boom"));

        mockMvc.perform(get(ApiPaths.PROJECTS)
                        .queryParam("token", "secret-query")
                        .header("Cookie", "session=secret-cookie")
                        .header("User-Agent", "integration-test")
                        .with(jwt().jwt(j -> j.subject(callerId.toString())
                                .claim("email", "reporter@example.com")
                                .claim("preferred_username", "reporter"))))
                .andExpect(status().isInternalServerError());

        List<SentryEvent> events = events();
        assertThat(events).hasSize(1);
        SentryEvent event = events.get(0);
        assertThat(event.getExceptions()).extracting(SentryException::getValue).containsExactly("boom");
        assertThat(event.getRelease()).isEqualTo("abc1234");
        assertThat(event.getEnvironment()).isEqualTo("test");
        assertThat(event.getUser()).isNotNull();
        assertThat(event.getUser().getId()).isEqualTo(callerId.toString());
        assertThat(event.getUser().getEmail()).isNull();
        assertThat(event.getUser().getUsername()).isNull();
        assertThat(event.getUser().getIpAddress()).isNull();
        assertThat(event.getTag("org_id")).isEqualTo(orgId.toString());
        assertThat(event.getBreadcrumbs()).isNullOrEmpty();
        assertThat(event.getRequest()).isNotNull();
        assertThat(event.getRequest().getQueryString()).isNull();
        assertThat(event.getRequest().getUrl()).doesNotContain("?");
        assertThat(event.getRequest().getCookies()).isNull();
        assertThat(event.getRequest().getHeaders())
                .containsEntry("User-Agent", "integration-test")
                .doesNotContainKeys("Authorization", "X-Api-Key", "Cookie");
        assertThat(event.getRequest().getHeaders().values())
                .noneMatch(value -> value.contains("secret"));
    }

    @Test
    @DisplayName("A mapped 4xx is not reported")
    void clientError_shouldNotBeReported() throws Exception {
        when(projectService.getProjectsForMember(any(), any())).thenThrow(new NotFoundException("No such project"));

        mockMvc.perform(get(ApiPaths.PROJECTS)
                        .with(jwt().jwt(j -> j.subject(callerId.toString()).claim("email", "reporter@example.com"))))
                .andExpect(status().isNotFound());

        assertThat(events()).isEmpty();
    }

    private static List<SentryEvent> events() throws Exception {
        Sentry.flush(2_000);
        List<SentryEvent> events = new ArrayList<>();
        for (SentryEnvelope envelope : ENVELOPES) {
            for (SentryEnvelopeItem item : envelope.getItems()) {
                if (item.getHeader().getType() == SentryItemType.Event) {
                    events.add(item.getEvent(serializer));
                }
            }
        }
        return events;
    }

    private static final class CapturingTransport implements ITransport {

        @Override
        public void send(SentryEnvelope envelope, Hint hint) {
            ENVELOPES.add(envelope);
        }

        @Override
        public void flush(long timeoutMillis) {
            // sends are synchronous
        }

        @Override
        public RateLimiter getRateLimiter() {
            return null;
        }

        @Override
        public void close(boolean isRestarting) {
            // nothing to release
        }

        @Override
        public void close() {
            // nothing to release
        }
    }
}
