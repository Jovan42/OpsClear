package com.opsclear.integration;

import com.opsclear.config.SchedulingConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The scheduler Spring Boot auto-configures for {@code @Scheduled} jobs gets {@link SchedulingConfig}'s error handler
 * (ADR-0065). The full application context can't be used: the test profile switches scheduling off so the pollers
 * don't write to the shared test database, so this starts just Boot's task scheduling with {@link SchedulingConfig}.
 */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Scheduled job errors are logged and reported (ADR-0065)")
class SchedulingErrorHandlerIntegrationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(SchedulingConfig.class);

    @Test
    @DisplayName("an exception thrown by a scheduled task goes to the log-and-report handler and is suppressed")
    void scheduledTaskFailure_shouldBeHandled(CapturedOutput output) {
        runner.run(context -> {
            ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);

            ScheduledFuture<?> run = scheduler.schedule(() -> {
                throw new IllegalStateException("poller failed");
            }, Instant.now());

            // The handler suppresses the exception, so the run completes normally.
            run.get(5, TimeUnit.SECONDS);
            assertThat(output).contains("Unexpected error in a scheduled job: poller failed");
        });
    }
}
