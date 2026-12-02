package com.opsclear.config;

import com.opsclear.security.OrgLockInterceptor;
import com.opsclear.security.SecurityUtils;
import io.sentry.Hint;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.Message;
import io.sentry.protocol.Request;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.User;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Scrubs every Sentry event before it leaves the app (ADR-0065). The only context kept is the user ID, the org ID,
 * the environment and the release:
 * <ul>
 *   <li>the {@code Authorization}, {@code X-Api-Key} and {@code Cookie} headers, cookies, the query string and the
 *       request environment (client address) are removed</li>
 *   <li>email addresses in the message (formatted text, template and parameters) and in every exception value,
 *       causes included, are masked: log lines and exception messages can carry them</li>
 *   <li>the user is reduced to its ID, taken from the security context (JWT {@code sub} or the API key's user); no
 *       email, username or IP</li>
 *   <li>the {@code org_id} tag is set from the org {@link OrgLockInterceptor} already resolved for the request. There
 *       is no database lookup here: this runs on the reporting thread, often because the database failed</li>
 *   <li>breadcrumbs are dropped: nothing records them today, and log-line breadcrumbs (for example "Created new user:
 *       &lt;email&gt;") would carry PII if a logging integration were ever added</li>
 * </ul>
 * Then {@link SentryEventThrottle} drops repeats of the same error. Background work has no request or security
 * context, so its events carry no user or org.
 */
@Component
@RequiredArgsConstructor
public class SentryEventScrubber implements SentryOptions.BeforeSendCallback {

    static final String ORG_ID_TAG = "org_id";
    static final String EMAIL_MASK = "[email]";
    static final Set<String> REMOVED_HEADERS = Set.of("authorization", "x-api-key", "cookie");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z0-9-]{2,}");

    private final SentryEventThrottle throttle;

    @Override
    public SentryEvent execute(@NonNull SentryEvent event, @NonNull Hint hint) {
        scrubRequest(event.getRequest());
        maskMessage(event.getMessage());
        maskExceptions(event.getExceptions());
        event.setBreadcrumbs(null);
        event.setUser(currentUserId().map(SentryEventScrubber::idOnly).orElse(null));
        requestOrgId().ifPresent(orgId -> event.setTag(ORG_ID_TAG, orgId.toString()));
        return throttle.allow(event) ? event : null;
    }

    static String maskEmails(String text) {
        return text == null ? null : EMAIL.matcher(text).replaceAll(EMAIL_MASK);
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

    private static void maskMessage(Message message) {
        if (message == null) {
            return;
        }
        message.setFormatted(maskEmails(message.getFormatted()));
        message.setMessage(maskEmails(message.getMessage()));
        List<String> params = message.getParams();
        if (params != null) {
            message.setParams(params.stream().map(SentryEventScrubber::maskEmails).toList());
        }
    }

    private static void maskExceptions(List<SentryException> exceptions) {
        if (exceptions != null) {
            exceptions.forEach(exception -> exception.setValue(maskEmails(exception.getValue())));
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

    // OrgLockInterceptor caches the caller's org on the request as an Optional<UUID>.
    private static Optional<UUID> requestOrgId() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return Optional.empty();
        }
        Object orgId = attributes.getAttribute(OrgLockInterceptor.ORG_ID_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (orgId instanceof Optional<?> cached && cached.orElse(null) instanceof UUID id) {
            return Optional.of(id);
        }
        return Optional.empty();
    }

    private static User idOnly(UUID userId) {
        User user = new User();
        user.setId(userId.toString());
        return user;
    }
}
