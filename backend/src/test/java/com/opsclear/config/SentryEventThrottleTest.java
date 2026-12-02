package com.opsclear.config;

import io.sentry.SentryEvent;
import io.sentry.protocol.Message;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.SentryStackFrame;
import io.sentry.protocol.SentryStackTrace;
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
            assertThat(throttle.allow(exceptionEvent("E", "error " + word(i)))).isTrue();
        }
        // Full and nothing expired: everything is forgotten, so a known error goes through again.
        assertThat(throttle.allow(exceptionEvent("E", "error " + word(0)))).isTrue();

        clock.now = START.plus(Duration.ofHours(2));
        for (int i = 1; i < SentryEventThrottle.MAX_KEYS; i++) {
            throttle.allow(exceptionEvent("F", "error " + word(i)));
        }
        // Full again: only "error 0" has expired. It's dropped, the recent ones are kept (no clear-all), so a recent
        // error is still throttled.
        assertThat(throttle.allow(exceptionEvent("F", "error " + word(1)))).isFalse();
    }

    @Test
    @DisplayName("counts errors that differ only in numbers or IDs as the same (a pool timeout during an outage)")
    void allow_shouldNormaliseNumbersAndIds() {
        SentryEventThrottle throttle = new SentryEventThrottle(Clock.fixed(START, ZoneOffset.UTC));

        assertThat(throttle.allow(exceptionEvent("org.springframework.jdbc.CannotGetJdbcConnectionException",
                "HikariPool-1 - Connection is not available, request timed out after 30004ms "
                        + "(total=0, active=0, idle=0, waiting=1)"))).isTrue();
        assertThat(throttle.allow(exceptionEvent("org.springframework.jdbc.CannotGetJdbcConnectionException",
                "HikariPool-1 - Connection is not available, request timed out after 30011ms "
                        + "(total=0, active=0, idle=0, waiting=2)"))).isFalse();
        assertThat(throttle.allow(exceptionEvent("org.jooq.exception.NoDataFoundException",
                "Schedule 0b8a3c1e-5d2f-4a6b-9c7d-1e2f3a4b5c6d not found"))).isTrue();
        assertThat(throttle.allow(exceptionEvent("org.jooq.exception.NoDataFoundException",
                "Schedule F1E2D3C4-B5A6-4978-8695-A4B3C2D1E0F9 not found"))).isFalse();
    }

    @Test
    @DisplayName("keys on a SHA-256 hash of the normalised text, not the text")
    void key_shouldBeNormalisedAndHashed() {
        String key = SentryEventThrottle.key(exceptionEvent("E", "user 0b8a3c1e-5d2f-4a6b-9c7d-1e2f3a4b5c6d took 31ms"));

        assertThat(key).isEqualTo("|E:user <id> took 0ms at ");
        assertThat(SentryEventThrottle.hash(key))
                .isEqualTo(SentryEventThrottle.hash("|E:user <id> took 0ms at "))
                .isNotEqualTo(SentryEventThrottle.hash("|E:user <id> took 0s at "))
                .doesNotContain("user")
                .hasSize(44);
    }

    @Test
    @DisplayName("tells the same exception thrown from two places in our code apart, by the newest com.opsclear frame")
    void allow_shouldKeepDifferentAppFramesApart() {
        SentryEventThrottle throttle = new SentryEventThrottle(Clock.fixed(START, ZoneOffset.UTC));
        SentryEvent fromPoller = exceptionEvent("E", "boom");
        fromPoller.getExceptions().get(0).setStacktrace(stack(
                frame("com.opsclear.scheduler.SchedulerPoller", "tick"),
                frame("com.opsclear.repository.RecurringScheduleRepository", "findDue"),
                frame("org.jooq.impl.AbstractQuery", "execute")));
        SentryEvent fromAlerts = exceptionEvent("E", "boom");
        fromAlerts.getExceptions().get(0).setStacktrace(stack(
                frame("com.opsclear.scheduler.DeadlineAlertJob", "checkDeadlines"),
                frame("org.jooq.impl.AbstractQuery", "execute")));
        SentryEvent noAppFrame = exceptionEvent("E", "boom");
        noAppFrame.getExceptions().get(0).setStacktrace(stack(frame("org.jooq.impl.AbstractQuery", "execute")));
        SentryEvent noFrames = exceptionEvent("E", "boom");
        noFrames.getExceptions().get(0).setStacktrace(new SentryStackTrace());

        assertThat(SentryEventThrottle.key(fromPoller))
                .isEqualTo("|E:boom at com.opsclear.repository.RecurringScheduleRepository.findDue");
        assertThat(throttle.allow(fromPoller)).isTrue();
        assertThat(throttle.allow(fromAlerts)).isTrue();
        assertThat(throttle.allow(noAppFrame)).isTrue();
        assertThat(throttle.allow(noFrames)).isFalse();
    }

    private static SentryStackTrace stack(SentryStackFrame... frames) {
        return new SentryStackTrace(List.of(frames));
    }

    private static SentryStackFrame frame(String module, String function) {
        SentryStackFrame frame = new SentryStackFrame();
        frame.setModule(module);
        frame.setFunction(function);
        return frame;
    }

    // Distinct keys without digits, which the throttle would normalise away: 0 -> "a", 26 -> "ba", ...
    private static String word(int i) {
        StringBuilder word = new StringBuilder();
        int n = i;
        do {
            word.insert(0, (char) ('a' + n % 26));
            n /= 26;
        } while (n > 0);
        return word.toString();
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
