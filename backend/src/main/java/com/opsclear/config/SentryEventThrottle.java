package com.opsclear.config;

import io.sentry.SentryEvent;
import io.sentry.protocol.Message;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.SentryStackFrame;
import io.sentry.protocol.SentryStackTrace;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Lets the same error through to Sentry at most once per {@link #WINDOW} (ADR-0065: the free plan has 5k events a
 * month). A job that fails every minute, for example {@code SchedulerPoller} during a database outage, would
 * otherwise send about 1,440 events a day and use up the quota in days. Two events count as the same error when they
 * have the same message template (if any), the same exception types and values (causes included) and the same newest
 * {@code com.opsclear} stack frame for each, once UUIDs and
 * numbers are normalised: a pool timeout "after 30004ms (total=0, waiting=1)" and one "after 30011ms (total=0,
 * waiting=2)" are the same error. Only a SHA-256 hash of that key is kept, not the text. Only the Sentry event is
 * throttled: the error is still logged every time.
 */
@Component
public class SentryEventThrottle {

    static final Duration WINDOW = Duration.ofHours(1);
    static final int MAX_KEYS = 1_000;
    private static final String APP_PACKAGE = "com.opsclear.";
    private static final Pattern UUID_PATTERN =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private final Clock clock;
    private final Map<String, Instant> lastSent = new ConcurrentHashMap<>();

    public SentryEventThrottle() {
        this(Clock.systemUTC());
    }

    SentryEventThrottle(Clock clock) {
        this.clock = clock;
    }

    /** {@code true} if the event should be sent: the first of its kind within the window. */
    public boolean allow(SentryEvent event) {
        Instant now = clock.instant();
        if (lastSent.size() >= MAX_KEYS) {
            lastSent.values().removeIf(sent -> !sent.plus(WINDOW).isAfter(now));
            if (lastSent.size() >= MAX_KEYS) {
                lastSent.clear();
            }
        }
        boolean[] allowed = {false};
        lastSent.compute(hash(key(event)), (key, sent) -> {
            if (sent == null || !sent.plus(WINDOW).isAfter(now)) {
                allowed[0] = true;
                return now;
            }
            return sent;
        });
        return allowed[0];
    }

    static String key(SentryEvent event) {
        StringBuilder key = new StringBuilder();
        Message message = event.getMessage();
        if (message != null) {
            key.append(message.getMessage() != null ? message.getMessage() : message.getFormatted());
        }
        List<SentryException> exceptions = event.getExceptions();
        if (exceptions != null) {
            for (SentryException exception : exceptions) {
                key.append('|').append(exception.getType()).append(':').append(exception.getValue())
                        .append(" at ").append(topAppFrame(exception));
            }
        }
        return DIGITS.matcher(UUID_PATTERN.matcher(key).replaceAll("<id>")).replaceAll("0");
    }

    // The newest com.opsclear frame (Sentry lists frames oldest first), so the same exception thrown from two places in
    // our code counts as two errors. Empty when there's none.
    private static String topAppFrame(SentryException exception) {
        SentryStackTrace stacktrace = exception.getStacktrace();
        List<SentryStackFrame> frames = stacktrace == null ? null : stacktrace.getFrames();
        if (frames == null) {
            return "";
        }
        for (int i = frames.size() - 1; i >= 0; i--) {
            SentryStackFrame frame = frames.get(i);
            if (frame.getModule() != null && frame.getModule().startsWith(APP_PACKAGE)) {
                return frame.getModule() + "." + frame.getFunction();
            }
        }
        return "";
    }

    static String hash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            // Every JVM has SHA-256
            throw new IllegalStateException(e);
        }
    }
}
