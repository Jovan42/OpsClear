package com.opsclear.config;

import io.sentry.NoOpScopes;
import io.sentry.spring.jakarta.SentryExceptionResolver;
import io.sentry.spring.jakarta.tracing.SpringMvcTransactionNameProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Sentry wiring (ADR-0065). Only real errors are reported: the 500s of {@code GlobalExceptionHandler}'s catch-all,
 * failures in {@code @Async} work ({@link AsyncConfig}) and in {@code @Scheduled} jobs ({@link SchedulingConfig}).
 * Log lines aren't sent: {@code sentry-logback} isn't on the classpath.
 *
 * <p>The starter's own MVC exception resolver would report every exception a controller throws, including the 4xx
 * ones {@code GlobalExceptionHandler} maps, so it's replaced here by one that reports to a no-op scope: the starter
 * backs off when this bean exists.
 */
@Configuration
public class SentryConfig {

    @Bean
    public SentryExceptionResolver sentryExceptionResolver() {
        return new SentryExceptionResolver(
                NoOpScopes.getInstance(), new SpringMvcTransactionNameProvider(), Ordered.LOWEST_PRECEDENCE);
    }
}
