package com.opsclear.config;

import io.sentry.SentryEvent;
import io.sentry.protocol.Message;
import io.sentry.protocol.SentryException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SentryEventThrottle")
class SentryEventThrottleTest {

    private static final Instant START = Instant.parse("2026-12-02T10:00:00Z");

    @Test
    @DisplayName("lets the first event through and drops the same error again within the hour")
    void allow_shouldDropRepeatsWithinWindow() {
        SentryEventThrottle throttle = new SentryEventThrottle(Clock.fixed(START, ZoneOffset.UTC));

        assertThat(throttle.allow(logEvent("Schedule {} has invalid timezone '{}', skipping", "Schedule 1 ..."))).isTrue();
        assertThat(throttle.allow(logEvent("Schedule {} has invalid timezone '{}', skipping", "Schedule 2 ...")))
                .isFalse();
    }

    @Test
    @DisplayName("lets the same error through again once the hour has passed")
    void allow_shouldAllowAgainAfterWindow() {
        MutableClock clock = new MutableClock(START);
        SentryEventThrottle throttle = new SentryEventThrottle(clock);
        SentryEvent event = exceptionEvent("org.jooq.exception.DataAccessException", "connection refused");

        assertThat(throttle.allow(event)).isTrue();
        clock.now = START.plus(SentryEventThrottle.WINDOW).minusSeconds(1);
        assertThat(throttle.allow(event)).isFalse();
        clock.now = START.plus(SentryEventThrottle.WINDOW);
        assertThat(throttle.allow(event)).isTrue();
    }

    @Test
    @DisplayName("treats different exception values, types or templates as different errors")
    void allow_shouldKeepDifferentErrorsApart() {
        SentryEventThrottle throttle = new SentryEventThrottle(Clock.fixed(START, ZoneOffset.UTC));

        assertThat(throttle.allow(exceptionEvent("java.lang.IllegalStateException", "boom"))).isTrue();
        assertThat(throttle.allow(exceptionEvent("java.lang.IllegalStateException", "bang"))).isTrue();
        assertThat(throttle.allow(exceptionEvent("java.lang.IllegalArgumentException", "boom"))).isTrue();
        assertThat(throttle.allow(logEvent("Failed to send {} alert", "Failed to send x alert"))).isTrue();
        assertThat(throttle.allow(logEvent(null, "Formatted only"))).isTrue();
        assertThat(throttle.allow(logEvent(null, "Formatted only"))).isFalse();
        assertThat(throttle.allow(new SentryEvent())).isTrue();
    }

    @Test
    @DisplayName("forgets expired errors, and everything if still full, once it tracks too many")
    void allow_shouldBoundItsMemory() {
        MutableClock clock = new MutableClock(START);
        SentryEventThrottle throttle = new SentryEventThrottle(clock);
        for (int i = 0; i < SentryEventThrottle.MAX_KEYS; i++) {
            assertThat(throttle.allow(exceptionEvent("E", "error " + i))).isTrue();
        }
        // Full and nothing expired: everything is forgotten, so a known error goes through again.
        assertThat(throttle.allow(exceptionEvent("E", "error 0"))).isTrue();

        clock.now = START.plus(Duration.ofHours(2));
        for (int i = 1; i < SentryEventThrottle.MAX_KEYS; i++) {
            throttle.allow(exceptionEvent("F", "error " + i));
        }
        // Full again: only "error 0" has expired. It's dropped, the recent ones are kept (no clear-all), so a recent
        // error is still throttled.
        assertThat(throttle.allow(exceptionEvent("F", "error 1"))).isFalse();
    }

    private static SentryEvent logEvent(String template, String formatted) {
        Message message = new Message();
        message.setMessage(template);
        message.setFormatted(formatted);
        SentryEvent event = new SentryEvent();
        event.setMessage(message);
        return event;
    }

    private static SentryEvent exceptionEvent(String type, String value) {
        SentryException exception = new SentryException();
        exception.setType(type);
        exception.setValue(value);
        SentryEvent event = new SentryEvent();
        event.setExceptions(List.of(exception));
        return event;
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
