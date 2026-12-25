package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;
import dev.vlfors.chainnews.events.internal.application.port.ProcessedEventStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * REL-15: retention of the shared outbox and of the processed-event inbox deletes only expired terminal rows,
 * never live work or ledger rows, and keeps deduplication inside the retention window.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class RetentionPersistenceIT {
    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext context;

    @Autowired
    ProcessedEventStore processedEvents;

    @Test
    void outboxRetentionDeletesOnlyExpiredPublishedAndDeadRowsOutsideTheLedger() {
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var expiredPublished = outbox("CANONICAL_EVENT", "PUBLISHED", now.minus(Duration.ofDays(20)));
        var recentPublished = outbox("CANONICAL_EVENT", "PUBLISHED", now.minus(Duration.ofDays(1)));
        var ledgerArticle = outbox("ARTICLE_EXTRACTION", "PUBLISHED", now.minus(Duration.ofDays(200)));
        var ledgerMention = outbox("EVENT_MENTION", "PUBLISHED", now.minus(Duration.ofDays(200)));
        var oldPending = outbox("CANONICAL_EVENT", "PENDING", now.minus(Duration.ofDays(200)));
        var oldInProgress = outbox("CANONICAL_EVENT", "IN_PROGRESS", now.minus(Duration.ofDays(200)));
        var expiredDead = outbox("CAUSAL_DECISION", "DEAD", now.minus(Duration.ofDays(100)));
        var recentDead = outbox("CAUSAL_DECISION", "DEAD", now.minus(Duration.ofDays(30)));

        int removed = purge("dev.vlfors.chainnews.ingestion.internal.adapter.outbox.OutboxRetention", now);

        assertThat(removed).isGreaterThanOrEqualTo(2);
        assertThat(exists("outbox_events", "event_id", expiredPublished)).isFalse();
        assertThat(exists("outbox_events", "event_id", expiredDead)).isFalse();
        assertThat(exists("outbox_events", "event_id", recentPublished)).isTrue();
        assertThat(exists("outbox_events", "event_id", recentDead)).isTrue();
        assertThat(exists("outbox_events", "event_id", ledgerArticle))
                .as("re-extraction ledger")
                .isTrue();
        assertThat(exists("outbox_events", "event_id", ledgerMention))
                .as("mention reprocessing ledger")
                .isTrue();
        assertThat(exists("outbox_events", "event_id", oldPending))
                .as("live work is never deleted")
                .isTrue();
        assertThat(exists("outbox_events", "event_id", oldInProgress)).isTrue();
        assertThat(purge("dev.vlfors.chainnews.ingestion.internal.adapter.outbox.OutboxRetention", now))
                .as("idempotent")
                .isZero();
    }

    @Test
    void inboxRetentionDeletesExpiredKeysAndKeepsDeduplicationInsideTheWindow() {
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var consumer = "retention-it-" + UUID.randomUUID();
        var expired = new ConsumedEvent(consumer, UUID.randomUUID(), "news.received");
        var recent = new ConsumedEvent(consumer, UUID.randomUUID(), "news.received");
        assertThat(processedEvents.claim(expired, now.minus(Duration.ofDays(40))))
                .isTrue();
        assertThat(processedEvents.claim(recent, now.minus(Duration.ofDays(29))))
                .isTrue();

        int removed = purge("dev.vlfors.chainnews.events.internal.adapter.persistence.ProcessedEventRetention", now);

        assertThat(removed).isGreaterThanOrEqualTo(1);
        assertThat(inboxRows(consumer)).isEqualTo(1);
        assertThat(processedEvents.claim(recent, now))
                .as("redelivery inside the window is still a duplicate")
                .isFalse();
        assertThat(processedEvents.claim(expired, now))
                .as("beyond the horizon the key is gone")
                .isTrue();
    }

    private int purge(String bean, Instant now) {
        try {
            Integer removed = ReflectionTestUtils.invokeMethod(context.getBean(Class.forName(bean)), "purge", now);
            return removed;
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private UUID outbox(String aggregateType, String status, Instant at) {
        var id = UUID.randomUUID();
        var utc = at.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, schema_version, payload, status, attempt_count, available_at,
                    created_at, published_at, locked_until, lock_token)
                VALUES (:id, :type, :id, 1, 'retention.test', 'retention.test.v1', :key, :id, 1, '{}'::jsonb, :status, 0,
                    :at, :at, :published, :lockedUntil, :lockToken)
                """)
                .param("id", id)
                .param("type", aggregateType)
                .param("key", id.toString())
                .param("status", status)
                .param("at", utc)
                .param("published", "PUBLISHED".equals(status) ? utc : null)
                .param("lockedUntil", "IN_PROGRESS".equals(status) ? utc.plusYears(1) : null)
                .param("lockToken", "IN_PROGRESS".equals(status) ? UUID.randomUUID() : null)
                .update();
        return id;
    }

    private boolean exists(String table, String column, UUID id) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE " + column + " = :id")
                        .param("id", id)
                        .query(Long.class)
                        .single()
                == 1;
    }

    private long inboxRows(String consumer) {
        return jdbc.sql("SELECT count(*) FROM consumer_inbox WHERE consumer_name = :c")
                .param("c", consumer)
                .query(Long.class)
                .single();
    }
}
