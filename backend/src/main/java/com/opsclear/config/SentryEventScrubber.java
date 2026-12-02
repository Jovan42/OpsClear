package com.opsclear.config;

import com.opsclear.model.OrganisationModel;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.security.SecurityUtils;
import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.Request;
import io.sentry.protocol.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Scrubs every Sentry event before it leaves the app (ADR-0065). The only context kept is the user ID, the org ID,
 * the environment and the release:
 * <ul>
 *   <li>the {@code Authorization}, {@code X-Api-Key} and {@code Cookie} headers, cookies, the query string and the
 *       request environment (client address) are removed</li>
 *   <li>the user is reduced to its ID, taken from the security context (JWT {@code sub} or the API key's user); no
 *       email, username or IP</li>
 *   <li>the {@code org_id} tag is set when the caller belongs to an organisation</li>
 *   <li>breadcrumbs are dropped, since log lines (for example "Created new user: &lt;email&gt;") can carry PII</li>
 * </ul>
 * Runs on the thread that reports the error, so a request's security context is still there. Background work has
 * none, so its events carry no user or org.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SentryEventScrubber implements SentryOptions.BeforeSendCallback {

    static final String ORG_ID_TAG = "org_id";
    static final Set<String> REMOVED_HEADERS = Set.of("authorization", "x-api-key", "cookie");

    private final OrganisationRepository organisationRepository;

    @Override
    public SentryEvent execute(@NonNull SentryEvent event, @NonNull Hint hint) {
        scrubRequest(event.getRequest());
        event.setBreadcrumbs(null);
        Optional<UUID> userId = currentUserId();
        event.setUser(userId.map(SentryEventScrubber::idOnly).orElse(null));
        userId.flatMap(this::orgOf).ifPresent(orgId -> event.setTag(ORG_ID_TAG, orgId.toString()));
        return event;
    }

    private static void scrubRequest(Request request) {
        if (request == null) {
            return;
        }
        Map<String, String> headers = request.getHeaders();
        if (headers != null) {
            Map<String, String> kept = new HashMap<>(headers);
            kept.keySet().removeIf(name -> REMOVED_HEADERS.contains(name.toLowerCase(Locale.ROOT)));
            request.setHeaders(kept);
        }
        request.setQueryString(null);
        request.setCookies(null);
        request.setEnvs(null);
        String url = request.getUrl();
        if (url != null && url.indexOf('?') >= 0) {
            request.setUrl(url.substring(0, url.indexOf('?')));
        }
    }

    private static Optional<UUID> currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        try {
            return Optional.of(SecurityUtils.resolveUserId(auth));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    // The org lookup can fail too (the error may be the database itself): then the event goes out without the tag.
    private Optional<UUID> orgOf(UUID userId) {
        try {
            return organisationRepository.findByMember(userId).map(OrganisationModel::getId);
        } catch (RuntimeException e) {
            log.debug("No org_id for the Sentry event: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private static User idOnly(UUID userId) {
        User user = new User();
        user.setId(userId.toString());
        return user;
    }
}
