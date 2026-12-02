package com.opsclear.config;

import io.sentry.Sentry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} jobs. {@code opsclear.scheduling.enabled=false} (test profile) switches them off, so a
 * poller or alert job running on a background thread, in this or in another cached test context sharing the same
 * database, can't write rows while an integration test cleans up. Tests call the jobs directly instead. On by
 * default, so production is unchanged.
 *
 * <p>An exception that escapes a scheduled job is logged and reported to Sentry (ADR-0065), then suppressed as
 * before, so the job still runs at its next trigger.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "opsclear.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
public class SchedulingConfig {

    @Bean
    public ThreadPoolTaskSchedulerCustomizer sentryErrorHandlerCustomizer() {
        return scheduler -> scheduler.setErrorHandler(SchedulingConfig::logAndCapture);
    }

    static void logAndCapture(Throwable ex) {
        log.error("Unexpected error in a scheduled job: {}", ex.getMessage(), ex);
        Sentry.captureException(ex);
    }
}
