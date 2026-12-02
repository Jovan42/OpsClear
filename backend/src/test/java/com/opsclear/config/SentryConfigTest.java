package com.opsclear.config;

import io.sentry.Sentry;
import io.sentry.spring.jakarta.SentryExceptionResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

@DisplayName("SentryConfig")
class SentryConfigTest {

    @Test
    @DisplayName("replaces the starter's MVC exception resolver with one that reports nothing and handles nothing")
    void sentryExceptionResolver_shouldReportNothing() {
        SentryExceptionResolver resolver = new SentryConfig().sentryExceptionResolver();

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            assertThat(resolver.resolveException(new MockHttpServletRequest(), new MockHttpServletResponse(), null,
                    new IllegalArgumentException("a 4xx GlobalExceptionHandler maps"))).isNull();

            sentry.verifyNoInteractions();
        }
        assertThat(resolver.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
    }
}
