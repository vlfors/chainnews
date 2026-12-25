package dev.vlfors.chainnews.ingestion.internal.adapter.observability;

import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionTelemetry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Counts only committed articles. A transaction rollback after the outbox
 * insert must not make the operational metric disagree with PostgreSQL.
 */
@Component
class MicrometerIngestionTelemetry implements IngestionTelemetry {

    private final Counter articlesIngested;
    private final MeterRegistry meterRegistry;

    MicrometerIngestionTelemetry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.articlesIngested = Counter.builder("articles.ingested")
                .description("Number of newly persisted canonical articles")
                .register(meterRegistry);
    }

    @Override
    public void articleIngested() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            articlesIngested.increment();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                articlesIngested.increment();
            }
        });
    }

    /** Labels are the configured source code and the bounded failure-type enum, never URLs. */
    @Override
    public void fetchFailure(String sourceCode, String failureType) {
        Counter.builder("ingestion.fetch.failures")
                .description("Provider-side article failures; alert on a high URL_RESOLUTION_FAILED rate")
                .tag("source", sourceCode)
                .tag("type", failureType)
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void checkpointSaveFailed(String sourceCode) {
        Counter.builder("ingestion.checkpoint.save.failures")
                .description("Runs whose checkpoint could not be saved; the next run repeats the window")
                .tag("source", sourceCode)
                .register(meterRegistry)
                .increment();
    }
}
