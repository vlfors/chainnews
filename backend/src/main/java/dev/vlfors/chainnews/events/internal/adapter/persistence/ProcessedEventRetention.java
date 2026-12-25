package dev.vlfors.chainnews.events.internal.adapter.persistence;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Deletes processed-event keys of {@code consumer_inbox} once they are older than the deduplication horizon.
 * The horizon must exceed Kafka topic retention plus the longest retry/requeue window: inside it a redelivered
 * event is still recognised as a duplicate. Bounded batches with {@code SKIP LOCKED} are safe across instances.
 */
@Component
@ConditionalOnProperty(
        prefix = "chainnews.events.inbox-retention",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
class ProcessedEventRetention {
    private static final Logger LOG = LoggerFactory.getLogger(ProcessedEventRetention.class);

    private final JdbcClient jdbc;
    private final Duration retention;
    private final int batchSize;
    private final int maxBatchesPerRun;
    private final Counter deleted;
    private final Counter failures;
    private final Timer duration;

    ProcessedEventRetention(
            JdbcClient jdbc,
            MeterRegistry registry,
            @Value("${chainnews.events.inbox-retention.retention:P30D}") Duration retention,
            @Value("${chainnews.events.inbox-retention.batch-size:500}") int batchSize,
            @Value("${chainnews.events.inbox-retention.max-batches-per-run:20}") int maxBatchesPerRun) {
        if (retention.compareTo(Duration.ofDays(1)) < 0) {
            throw new IllegalArgumentException("inbox retention must be at least one day");
        }
        if (batchSize < 1 || batchSize > 10_000 || maxBatchesPerRun < 1) {
            throw new IllegalArgumentException(
                    "inbox retention: batch-size must be 1..10000 and max-batches-per-run >= 1");
        }
        this.jdbc = jdbc;
        this.retention = retention;
        this.batchSize = batchSize;
        this.maxBatchesPerRun = maxBatchesPerRun;
        this.deleted = Counter.builder("consumer.inbox.retention.deleted").register(registry);
        this.failures = Counter.builder("consumer.inbox.retention.failures").register(registry);
        this.duration = Timer.builder("consumer.inbox.retention.duration").register(registry);
    }

    @Scheduled(
            fixedDelayString = "${chainnews.events.inbox-retention.interval:PT1H}",
            initialDelayString = "${chainnews.events.inbox-retention.initial-delay:PT10M}")
    void scheduled() {
        try {
            var removed = purge(Instant.now());
            if (removed > 0) LOG.info("consumer inbox retention deleted rows={}", removed);
        } catch (RuntimeException failure) {
            failures.increment();
            LOG.warn(
                    "consumer inbox retention failed error={}",
                    failure.getClass().getSimpleName());
        }
    }

    int purge(Instant now) {
        return duration.record(() -> {
            var before = now.minus(retention).atOffset(ZoneOffset.UTC);
            var total = 0;
            for (var batch = 0; batch < maxBatchesPerRun; batch++) {
                var removed = jdbc.sql("""
                        DELETE FROM consumer_inbox WHERE (consumer_name, event_id) IN (
                            SELECT consumer_name, event_id FROM consumer_inbox
                            WHERE processed_at < :before
                            ORDER BY processed_at
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED)
                        """)
                        .param("before", before)
                        .param("limit", batchSize)
                        .update();
                total += removed;
                deleted.increment(removed);
                if (removed < batchSize) break;
            }
            return total;
        });
    }
}
