package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

import java.time.Duration;

/** Keeps budget-paused work in Kafka instead of spending finite failure retries or sending it to a DLT. */
final class PaidBudgetKafkaBackOff {
    private PaidBudgetKafkaBackOff() {}

    static BackOff trackingBackOff(Duration retryDelay, long boundedRetries) {
        // Spring Kafka bypasses a dynamic back-off function when the constructor receives zero retries.
        return new FixedBackOff(retryDelay.toMillis(), Math.max(1L, boundedRetries));
    }

    static BackOff forFailure(Throwable failure, Duration retryDelay, long boundedRetries) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PaidBudgetBlockedException) {
                return new FixedBackOff(retryDelay.toMillis(), FixedBackOff.UNLIMITED_ATTEMPTS);
            }
        }
        return new FixedBackOff(retryDelay.toMillis(), boundedRetries);
    }
}
