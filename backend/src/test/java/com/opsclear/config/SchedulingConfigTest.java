package com.opsclear.config;

import io.sentry.Sentry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ErrorHandler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("SchedulingConfig")
class SchedulingConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SchedulingConfig.class);

    @Test
    @DisplayName("enables scheduling when the property is missing (production default)")
    void shouldEnableScheduling_whenPropertyMissing() {
        runner.run(context -> assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class));
    }

    @Test
    @DisplayName("enables scheduling when opsclear.scheduling.enabled=true")
    void shouldEnableScheduling_whenPropertyTrue() {
        runner.withPropertyValues("opsclear.scheduling.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class));
    }

    @Test
    @DisplayName("disables scheduling when opsclear.scheduling.enabled=false (test profile)")
    void shouldDisableScheduling_whenPropertyFalse() {
        runner.withPropertyValues("opsclear.scheduling.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class));
    }

    @Test
    @DisplayName("registers the scheduler customizer that reports job errors")
    void shouldRegisterErrorHandlerCustomizer() {
        runner.run(context -> assertThat(context).hasSingleBean(ThreadPoolTaskSchedulerCustomizer.class));
    }

    @Test
    @DisplayName("an exception escaping a scheduled job is logged and reported to Sentry (ADR-0065)")
    void errorHandler_shouldLogAndCapture(CapturedOutput output) {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        new SchedulingConfig().sentryErrorHandlerCustomizer().customize(scheduler);
        ArgumentCaptor<ErrorHandler> errorHandler = ArgumentCaptor.forClass(ErrorHandler.class);
        verify(scheduler).setErrorHandler(errorHandler.capture());
        RuntimeException failure = new IllegalStateException("poller failed");

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            errorHandler.getValue().handleError(failure);

            sentry.verify(() -> Sentry.captureException(failure));
        }
        assertThat(output).contains("Unexpected error in a scheduled job: poller failed");
    }
}
