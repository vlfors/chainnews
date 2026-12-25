package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.BackOffExecution;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class PaidBudgetKafkaBackOffTest {
    @Test
    void budgetBlockNestedByAnAdapterNeverExhaustsIntoTheDlt() {
        var backOff = PaidBudgetKafkaBackOff.forFailure(
                new EventExtractionCallException(new PaidBudgetBlockedException("RUN_OUTPUT_TOKEN_LIMIT")),
                Duration.ofMillis(5),
                1);
        var execution = backOff.start();

        for (int attempt = 0; attempt < 20; attempt++) {
            assertThat(execution.nextBackOff()).isEqualTo(5);
        }
    }

    @Test
    void providerFailuresKeepTheNormalBoundedKafkaPolicy() {
        var execution = PaidBudgetKafkaBackOff.forFailure(
                        new EventExtractionCallException(new IllegalStateException("provider failed")),
                        Duration.ofMillis(5),
                        1)
                .start();

        assertThat(execution.nextBackOff()).isEqualTo(5);
        assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }
}
