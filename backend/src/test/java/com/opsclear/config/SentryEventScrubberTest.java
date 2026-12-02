package com.opsclear.config;

import com.opsclear.security.OrgLockInterceptor;
import io.sentry.Breadcrumb;
import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.protocol.Message;
import io.sentry.protocol.Request;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SentryEventScrubber")
class SentryEventScrubberTest {

    @Mock private SentryEventThrottle throttle;

    private SentryEventScrubber scrubber;
    private final UUID userId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        scrubber = new SentryEventScrubber(throttle);
        lenient().when(throttle.allow(any())).thenReturn(true);
    }

    @AfterEach
    void clearContexts() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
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
    @DisplayName("keeps only the user ID from the JWT and sets org_id from the org resolved for the request")
    void execute_shouldKeepUserIdOnlyAndTagOrg_forJwtCaller() {
        authenticateWithJwt();
        requestWithOrg(Optional.of(orgId));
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
        requestWithOrg(Optional.empty());

        SentryEvent result = scrubber.execute(new SentryEvent(), new Hint());

        assertThat(result.getUser().getId()).isEqualTo(userId.toString());
        assertThat(result.getTag(SentryEventScrubber.ORG_ID_TAG)).isNull();
    }

    @Test
    @DisplayName("sets no org_id when the request has no resolved org (lock-out off, or an allowlisted path)")
    void execute_shouldSkipOrgTag_whenRequestHasNoResolvedOrg() {
        authenticateWithJwt();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));

        SentryEvent result = scrubber.execute(new SentryEvent(), new Hint());

        assertThat(result.getUser().getId()).isEqualTo(userId.toString());
        assertThat(result.getTag(SentryEventScrubber.ORG_ID_TAG)).isNull();
    }

    @Test
    @DisplayName("masks email addresses in the formatted message, its template and its parameters")
    void execute_shouldMaskEmailsInMessage() {
        SentryEvent event = new SentryEvent();
        Message message = new Message();
        message.setMessage("Created new user: {} (also a.b+c@sub.example.co.uk)");
        message.setFormatted("Created new user: someone@example.com (also a.b+c@sub.example.co.uk)");
        message.setParams(List.of("someone@example.com", "42"));
        event.setMessage(message);

        Message result = scrubber.execute(event, new Hint()).getMessage();

        assertThat(result.getFormatted()).isEqualTo("Created new user: [email] (also [email])");
        assertThat(result.getMessage()).isEqualTo("Created new user: {} (also [email])");
        assertThat(result.getParams()).containsExactly("[email]", "42");
    }

    @Test
    @DisplayName("handles a message without template, text or parameters")
    void execute_shouldHandleEmptyMessage() {
        SentryEvent event = new SentryEvent();
        event.setMessage(new Message());

        Message result = scrubber.execute(event, new Hint()).getMessage();

        assertThat(result.getFormatted()).isNull();
        assertThat(result.getParams()).isNull();
    }

    @Test
    @DisplayName("masks email addresses in every exception value, causes included")
    void execute_shouldMaskEmailsInExceptionValues() {
        SentryException top = new SentryException();
        top.setType("DuplicateKeyException");
        top.setValue("duplicate key: Key (email)=(someone@example.com) already exists.");
        SentryException cause = new SentryException();
        cause.setType("PSQLException");
        cause.setValue("Detail: Key (email)=(someone@example.com) already exists.");
        SentryException noValue = new SentryException();
        SentryEvent event = new SentryEvent();
        event.setExceptions(List.of(top, cause, noValue));

        List<SentryException> result = scrubber.execute(event, new Hint()).getExceptions();

        assertThat(result).extracting(SentryException::getValue).containsExactly(
                "duplicate key: Key (email)=([email]) already exists.",
                "Detail: Key (email)=([email]) already exists.",
                null);
    }

    @Test
    @DisplayName("drops the event when the throttle has already let the same error through")
    void execute_shouldDropEvent_whenThrottled() {
        when(throttle.allow(any())).thenReturn(false);

        assertThat(scrubber.execute(new SentryEvent(), new Hint())).isNull();
    }

    @Test
    @DisplayName("masks the email in a PostgreSQL unique-violation Detail, should the driver setting ever be missing")
    void maskEmails_shouldMaskPostgresDetail() {
        String ciMessage = "ERROR: duplicate key value violates unique constraint \"uk_users_email\"\n"
                + "  Detail: Key (email)=(reporter@example.com) already exists.";

        assertThat(SentryEventScrubber.maskEmails(ciMessage))
                .endsWith("Detail: Key (email)=([email]) already exists.")
                .doesNotContain("reporter@example.com");
    }

    @Test
    @DisplayName("maskEmails leaves text without an email alone and passes null through")
    void maskEmails_shouldOnlyTouchEmails() {
        assertThat(SentryEventScrubber.maskEmails("Schedule 42 has invalid timezone 'Mars/Base'"))
                .isEqualTo("Schedule 42 has invalid timezone 'Mars/Base'");
        assertThat(SentryEventScrubber.maskEmails(null)).isNull();
        assertThat(SentryEventScrubber.maskEmails("to owner@shop.xn--p1ai and ops@example.co2"))
                .isEqualTo("to [email] and [email]");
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
    }

    @Test
    @DisplayName("sets no user for an anonymous caller")
    void execute_shouldSetNoUser_forAnonymousCaller() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertThat(scrubber.execute(new SentryEvent(), new Hint()).getUser()).isNull();
    }

    @Test
    @DisplayName("sets no user for an unauthenticated token")
    void execute_shouldSetNoUser_forUnauthenticatedToken() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId.toString(), null));

        assertThat(scrubber.execute(new SentryEvent(), new Hint()).getUser()).isNull();
    }

    @Test
    @DisplayName("sets no user when the principal isn't a user ID")
    void execute_shouldSetNoUser_whenPrincipalIsNotAUserId() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "not-a-uuid", null, AuthorityUtils.NO_AUTHORITIES));

        assertThat(scrubber.execute(new SentryEvent(), new Hint()).getUser()).isNull();
    }

    private void authenticateWithJwt() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject(userId.toString())
                .claim("email", "someone@example.com").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, AuthorityUtils.NO_AUTHORITIES));
    }

    private static void requestWithOrg(Optional<UUID> orgId) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(OrgLockInterceptor.ORG_ID_ATTRIBUTE, orgId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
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
