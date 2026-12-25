package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Retention of terminal rows of the shared {@code outbox_events} table. PENDING and IN_PROGRESS rows are never
 * deleted. Aggregate types in {@code preservedAggregateTypes} are kept forever: other modules read them as a
 * durable "already queued" ledger (article re-extraction, mention reprocessing), so deleting them would queue
 * paid work again.
 */
@ConfigurationProperties("chainnews.ingestion.outbox.retention")
record OutboxRetentionProperties(
        Boolean enabled,
        Duration publishedRetention,
        Duration deadRetention,
        List<String> preservedAggregateTypes,
        Integer batchSize,
        Integer maxBatchesPerRun) {
    static final List<String> LEDGER_AGGREGATE_TYPES = List.of("ARTICLE_EXTRACTION", "EVENT_MENTION");

    OutboxRetentionProperties {
        enabled = enabled == null || enabled;
        publishedRetention = publishedRetention == null ? Duration.ofDays(14) : publishedRetention;
        deadRetention = deadRetention == null ? Duration.ofDays(90) : deadRetention;
        preservedAggregateTypes = preservedAggregateTypes == null
                ? LEDGER_AGGREGATE_TYPES
                : preservedAggregateTypes.stream()
                        .map(String::strip)
                        .filter(type -> !type.isEmpty())
                        .toList();
        batchSize = batchSize == null ? 500 : batchSize;
        maxBatchesPerRun = maxBatchesPerRun == null ? 20 : maxBatchesPerRun;
        if (publishedRetention.compareTo(Duration.ofDays(1)) < 0 || deadRetention.compareTo(publishedRetention) < 0) {
            throw new IllegalArgumentException(
                    "outbox retention: published-retention must be >= 1 day and dead-retention >= published-retention");
        }
        if (batchSize < 1 || batchSize > 10_000 || maxBatchesPerRun < 1) {
            throw new IllegalArgumentException(
                    "outbox retention: batch-size must be 1..10000 and max-batches-per-run >= 1");
        }
    }
}
