package dev.vlfors.chainnews.events.internal.adapter.observability;

import dev.vlfors.chainnews.events.internal.application.port.ResolutionRetrievalTelemetry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Counts unresolved retrieval outcomes after the surrounding transaction commits. */
@Component
public class MicrometerResolutionRetrievalTelemetry implements ResolutionRetrievalTelemetry {

    static final String COUNTER = "event_resolution_retrieval_total";

    private final MeterRegistry registry;

    public MicrometerResolutionRetrievalTelemetry(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void attempted() {
        increment("attempted");
    }

    @Override
    public void succeeded() {
        increment("succeeded");
    }

    @Override
    public void retryableFailed() {
        increment("retryable_failed");
    }

    @Override
    public void exhausted() {
        increment("exhausted");
    }

    private void increment(String outcome) {
        var counter = registry.counter(COUNTER, "outcome", outcome);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            counter.increment();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                counter.increment();
            }
        });
    }
}
