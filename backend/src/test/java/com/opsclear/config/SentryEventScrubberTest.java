package com.opsclear.config;

import com.opsclear.model.OrganisationModel;
import com.opsclear.repository.OrganisationRepository;
import io.sentry.Breadcrumb;
import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.protocol.Request;
import io.sentry.protocol.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SentryEventScrubber")
class SentryEventScrubberTest {

    @Mock private OrganisationRepository organisationRepository;

    private SentryEventScrubber scrubber;
    private final UUID userId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        scrubber = new SentryEventScrubber(organisationRepository);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("removes the Authorization, X-Api-Key and Cookie headers in any case and keeps the others")
    void execute_shouldRemoveSecretHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer token");
        headers.put("x-api-key", "opck_secret");
        headers.put("COOKIE", "session=1");
        headers.put("User-Agent", "browser");
        SentryEvent event = eventWithRequest(headers, "https://opsclear.app/api/projects");

        SentryEvent result = scrubber.execute(event, new Hint());

        assertThat(result.getRequest().getHeaders()).containsOnly(Map.entry("User-Agent", "browser"));
    }

    @Test
    @DisplayName("removes the query string, cookies and request environment, and a query left in the URL")
    void execute_shouldRemoveQueryStringCookiesAndEnv() {
        SentryEvent event = eventWithRequest(Map.of(), "https://opsclear.app/api/invites/abc?token=secret");
        event.getRequest().setQueryString("token=secret");
        event.getRequest().setCookies("session=1");
        event.getRequest().setEnvs(Map.of("REMOTE_ADDR", "203.0.113.7"));

        SentryEvent result = scrubber.execute(event, new Hint());

        assertThat(result.getRequest().getQueryString()).isNull();
        assertThat(result.getRequest().getCookies()).isNull();
        assertThat(result.getRequest().getEnvs()).isNullOrEmpty();
        assertThat(result.getRequest().getUrl()).isEqualTo("https://opsclear.app/api/invites/abc");
    }

    @Test
    @DisplayName("leaves a URL without a query string as it is")
    void execute_shouldKeepUrlWithoutQuery() {
        SentryEvent event = eventWithRequest(Map.of(), "https://opsclear.app/api/projects");

        assertThat(scrubber.execute(event, new Hint()).getRequest().getUrl())
                .isEqualTo("https://opsclear.app/api/projects");
    }

    @Test
    @DisplayName("handles a request without headers or URL")
    void execute_shouldHandleRequestWithoutHeadersOrUrl() {
        SentryEvent event = new SentryEvent();
        event.setRequest(new Request());

        SentryEvent result = scrubber.execute(event, new Hint());

        assertThat(result.getRequest().getHeaders()).isNull();
        assertThat(result.getRequest().getUrl()).isNull();
    }

    @Test
    @DisplayName("drops breadcrumbs, which can carry PII from log lines")
    void execute_shouldDropBreadcrumbs() {
        SentryEvent event = new SentryEvent();
        event.setBreadcrumbs(List.of(new Breadcrumb("Created new user: someone@example.com")));

        assertThat(scrubber.execute(event, new Hint()).getBreadcrumbs()).isNullOrEmpty();
    }

    @Test
    @DisplayName("keeps only the user ID from the JWT and sets org_id when the caller has an organisation")
    void execute_shouldKeepUserIdOnlyAndTagOrg_forJwtCaller() {
        authenticateWithJwt();
        when(organisationRepository.findByMember(userId))
                .thenReturn(Optional.of(OrganisationModel.builder().id(orgId).build()));
        SentryEvent event = new SentryEvent();
        User user = new User();
        user.setId("something-else");
        user.setEmail("someone@example.com");
        user.setUsername("someone");
        user.setIpAddress("203.0.113.7");
        user.setData(Map.of("plan", "pro"));
        event.setUser(user);

        SentryEvent result = scrubber.execute(event, new Hint());

        assertThat(result.getUser().getId()).isEqualTo(userId.toString());
        assertThat(result.getUser().getEmail()).isNull();
        assertThat(result.getUser().getUsername()).isNull();
        assertThat(result.getUser().getIpAddress()).isNull();
        assertThat(result.getUser().getData()).isNullOrEmpty();
        assertThat(result.getTag(SentryEventScrubber.ORG_ID_TAG)).isEqualTo(orgId.toString());
    }

    @Test
    @DisplayName("uses the API key's user as the user ID")
    void execute_shouldUseApiKeyUser() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                userId.toString(), null, AuthorityUtils.NO_AUTHORITIES));
        when(organisationRepository.findByMember(userId)).thenReturn(Optional.empty());

        SentryEvent result = scrubber.execute(new SentryEvent(), new Hint());

        assertThat(result.getUser().getId()).isEqualTo(userId.toString());
        assertThat(result.getTag(SentryEventScrubber.ORG_ID_TAG)).isNull();
    }

    @Test
    @DisplayName("sets no org_id but keeps the user when the org lookup fails")
    void execute_shouldSkipOrgTag_whenLookupFails() {
        authenticateWithJwt();
        when(organisationRepository.findByMember(userId)).thenThrow(new IllegalStateException("database down"));

        SentryEvent result = scrubber.execute(new SentryEvent(), new Hint());

        assertThat(result.getUser().getId()).isEqualTo(userId.toString());
        assertThat(result.getTag(SentryEventScrubber.ORG_ID_TAG)).isNull();
    }

    @Test
    @DisplayName("removes the user and sets no org_id without an authenticated caller (background work)")
    void execute_shouldRemoveUser_withoutAuthentication() {
        SentryEvent event = new SentryEvent();
        User user = new User();
        user.setEmail("someone@example.com");
        event.setUser(user);

        SentryEvent result = scrubber.execute(event, new Hint());

        assertThat(result.getUser()).isNull();
        assertThat(result.getTag(SentryEventScrubber.ORG_ID_TAG)).isNull();
        verifyNoInteractions(organisationRepository);
    }

    @Test
    @DisplayName("sets no user for an anonymous caller")
    void execute_shouldSetNoUser_forAnonymousCaller() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertThat(scrubber.execute(new SentryEvent(), new Hint()).getUser()).isNull();
        verifyNoInteractions(organisationRepository);
    }

    @Test
    @DisplayName("sets no user for an unauthenticated token")
    void execute_shouldSetNoUser_forUnauthenticatedToken() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId.toString(), null));

        assertThat(scrubber.execute(new SentryEvent(), new Hint()).getUser()).isNull();
        verifyNoInteractions(organisationRepository);
    }

    @Test
    @DisplayName("sets no user when the principal isn't a user ID")
    void execute_shouldSetNoUser_whenPrincipalIsNotAUserId() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "not-a-uuid", null, AuthorityUtils.NO_AUTHORITIES));

        assertThat(scrubber.execute(new SentryEvent(), new Hint()).getUser()).isNull();
        verifyNoInteractions(organisationRepository);
    }

    private void authenticateWithJwt() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject(userId.toString())
                .claim("email", "someone@example.com").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, AuthorityUtils.NO_AUTHORITIES));
    }

    private static SentryEvent eventWithRequest(Map<String, String> headers, String url) {
        Request request = new Request();
        request.setHeaders(headers);
        request.setUrl(url);
        SentryEvent event = new SentryEvent();
        event.setRequest(request);
        return event;
    }
}
