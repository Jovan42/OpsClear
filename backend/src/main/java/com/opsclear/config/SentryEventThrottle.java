package com.opsclear.config;

import io.sentry.SentryEvent;
import io.sentry.protocol.Message;
import io.sentry.protocol.SentryException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets the same error through to Sentry at most once per {@link #WINDOW} (ADR-0065: the free plan has 5k events a
 * month). A job that fails every minute, for example {@code SchedulerPoller} during a database outage, would
 * otherwise send about 1,440 events a day and use up the quota in days. Two events count as the same error when they
 * have the same message template (if any) and the same exception types and values, causes included. Only the Sentry
 * event is throttled: the error is still logged every time.
 */
@Component
public class SentryEventThrottle {

    static final Duration WINDOW = Duration.ofHours(1);
    static final int MAX_KEYS = 1_000;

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
        lastSent.compute(key(event), (key, sent) -> {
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
                key.append('|').append(exception.getType()).append(':').append(exception.getValue());
            }
        }
        return key.toString();
    }
}
