package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * Deletes expired terminal outbox rows in bounded batches. {@code FOR UPDATE SKIP LOCKED} lets several instances
 * run concurrently without waiting on or double-deleting each other's rows; a run stops after
 * {@code max-batches-per-run} so one tick never holds a long transaction.
 */
@Component
@ConditionalOnProperty(
        prefix = "chainnews.ingestion.outbox.retention",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
class OutboxRetention {
    private static final Logger LOG = LoggerFactory.getLogger(OutboxRetention.class);
    /** Never matches a real aggregate type; keeps {@code NOT IN} valid when nothing is preserved. */
    private static final String NO_TYPE = "";

    private final JdbcClient jdbc;
    private final OutboxRetentionProperties properties;
    private final Clock clock;
    private final Map<String, Counter> deleted;
    private final Counter failures;
    private final Timer duration;

    OutboxRetention(JdbcClient jdbc, OutboxRetentionProperties properties, Clock clock, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
        this.deleted = Map.of(
                "PUBLISHED",
                        Counter.builder("outbox.retention.deleted")
                                .tag("status", "PUBLISHED")
                                .register(registry),
                "DEAD",
                        Counter.builder("outbox.retention.deleted")
                                .tag("status", "DEAD")
                                .register(registry));
        this.failures = Counter.builder("outbox.retention.failures").register(registry);
        this.duration = Timer.builder("outbox.retention.duration").register(registry);
    }

    @Scheduled(
            fixedDelayString = "${chainnews.ingestion.outbox.retention.interval:PT1H}",
            initialDelayString = "${chainnews.ingestion.outbox.retention.initial-delay:PT10M}")
    void scheduled() {
        try {
            var removed = purge(clock.instant());
            if (removed > 0) LOG.info("outbox retention deleted rows={}", removed);
        } catch (RuntimeException failure) {
            failures.increment();
            LOG.warn("outbox retention failed error={}", failure.getClass().getSimpleName());
        }
    }

    /** Deletes up to {@code max-batches-per-run} batches per status and returns the number of rows removed. */
    int purge(Instant now) {
        return duration.record(() -> purge("PUBLISHED", "published_at", now.minus(properties.publishedRetention()))
                + purge("DEAD", "created_at", now.minus(properties.deadRetention())));
    }

    private int purge(String status, String timestampColumn, Instant before) {
        var preserved = properties.preservedAggregateTypes().isEmpty()
                ? List.of(NO_TYPE)
                : properties.preservedAggregateTypes();
        var total = 0;
        for (var batch = 0; batch < properties.maxBatchesPerRun(); batch++) {
            // timestampColumn is one of two constants above, never input.
            var removed = jdbc.sql("""
                    DELETE FROM outbox_events WHERE event_id IN (
                        SELECT event_id FROM outbox_events
                        WHERE status = :status AND %s < :before AND aggregate_type NOT IN (:preserved)
                        ORDER BY %s
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED)
                    """.formatted(timestampColumn, timestampColumn))
                    .param("status", status)
                    .param("before", before.atOffset(ZoneOffset.UTC))
                    .param("preserved", preserved)
                    .param("limit", properties.batchSize())
                    .update();
            total += removed;
            deleted.get(status).increment(removed);
            if (removed < properties.batchSize()) break;
        }
        return total;
    }
}
