package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.event.CanonicalEventChanged;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEventChangePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

/**
 * Records baseline facts/evidence history for Events that predate history, once.
 * Each Event is versioned in its own transaction through the same mechanism as v2
 * publication; when its facts drifted from the last published fingerprint the new
 * version gets a new constraint snapshot and is published as v2 in that transaction.
 */
@Component
@Order(5)
@ConditionalOnProperty(
        prefix = "chainnews.events.history-backfill",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
class EventHistoryBackfill implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(EventHistoryBackfill.class);
    private static final int PAGE = 250;

    private final JdbcClient jdbc;
    private final CanonicalEventFactsView view;
    private final CanonicalEventChangePublisher publisher;
    private final TransactionTemplate transactions;

    EventHistoryBackfill(
            JdbcClient jdbc,
            CanonicalEventFactsView view,
            CanonicalEventChangePublisher publisher,
            TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.view = view;
        this.publisher = publisher;
        this.transactions = transactions;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (completed()) return;
        long processed = 0;
        long skipped = 0;
        var cursor = new UUID(0, 0);
        while (true) {
            var ids = view.idsAfter(cursor, PAGE);
            if (ids.isEmpty()) break;
            for (var eventId : ids) {
                try {
                    transactions.executeWithoutResult(status -> backfill(eventId));
                    processed++;
                } catch (RuntimeException invalid) {
                    // Only rows that cannot form valid facts end up here; they never reach Candidate Search either.
                    skipped++;
                    log.warn(
                            "event history backfill skipped eventId={} error={}",
                            eventId,
                            invalid.getClass().getSimpleName());
                }
            }
            cursor = ids.getLast();
        }
        jdbc.sql("""
                INSERT INTO event_history_backfill_state (singleton, completed_at, processed_count, skipped_count)
                VALUES (TRUE, CURRENT_TIMESTAMP, :processed, :skipped)
                ON CONFLICT (singleton) DO NOTHING
                """).param("processed", processed).param("skipped", skipped).update();
        log.info("event history backfill completed processed={} skipped={}", processed, skipped);
    }

    void backfill(UUID eventId) {
        var state = view.findVersionedState(eventId);
        if (state.isEmpty() || !state.orElseThrow().advanced()) return;
        jdbc.sql("""
                INSERT INTO event_constraint_snapshots (
                    event_id, snapshot_version, membership_version, canonical_type,
                    raw_type_label, classification_state, classification_version,
                    canonical_constraints, consistency_status, lifecycle_status, resolution_decision_id
                )
                SELECT event.id,
                       (SELECT COALESCE(MAX(snapshot_version), 0) + 1
                        FROM event_constraint_snapshots WHERE event_id = event.id),
                       event.membership_version, event.canonical_type,
                       event.raw_type_label, event.classification_state, event.classification_version,
                       event.canonical_constraints,
                       event.consistency_status, event.lifecycle_status, NULL
                FROM events event WHERE event.id = :eventId
                """).param("eventId", eventId).update();
        var traceId = UUID.randomUUID();
        publisher.publishCandidateFacts(new CanonicalEventChanged(
                UUID.randomUUID(),
                eventId,
                state.orElseThrow().facts().membershipVersion(),
                traceId,
                traceId,
                Instant.now(),
                CanonicalEventChanged.CURRENT_SCHEMA_VERSION));
    }

    private boolean completed() {
        return jdbc.sql("SELECT 1 FROM event_history_backfill_state WHERE singleton")
                .query(Integer.class)
                .optional()
                .isPresent();
    }
}
