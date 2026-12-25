package dev.vlfors.chainnews.graph.internal.adapter.persistence;

import dev.vlfors.chainnews.graph.internal.adapter.messaging.GraphProjectionTopics;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionNotificationBarrier;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Bridges the transactional outbox to Kafka replay capture. Reads only the shared outbox delivery
 * state (status/created_at of graph notification rows), never another module's business tables.
 * Only rows recorded since the rebuild started matter: older changes are in the exports.
 */
@Component
public class JdbcProjectionNotificationBarrier implements ProjectionNotificationBarrier {
    private final JdbcClient jdbc;
    private final GraphProjectionTopics topics;
    private final Duration timeout;

    public JdbcProjectionNotificationBarrier(
            JdbcClient jdbc,
            GraphProjectionTopics topics,
            @Value("${chainnews.graph.rebuild.outbox-timeout:PT30S}") Duration timeout) {
        this.jdbc = jdbc;
        this.topics = topics;
        this.timeout = timeout;
    }

    @Override
    public void awaitPublished(Instant since, Instant until) {
        var deadline = Instant.now().plus(timeout);
        while (true) {
            var states = jdbc.sql("""
                    SELECT count(*) FILTER (WHERE status IN ('PENDING','IN_PROGRESS')) AS pending,
                           count(*) FILTER (WHERE status='DEAD') AS dead
                    FROM outbox_events
                    WHERE topic IN (:topics)
                      AND created_at >= :since AND created_at <= :until
                    """)
                    .param("topics", topics.all())
                    .param("since", since.atOffset(ZoneOffset.UTC))
                    .param("until", until.atOffset(ZoneOffset.UTC))
                    .query((row, n) -> new States(row.getLong("pending"), row.getLong("dead")))
                    .single();
            if (states.dead() > 0) throw new GraphProjectionNotReadyException("OUTBOX_DEAD");
            if (states.pending() == 0) return;
            if (!Instant.now().isBefore(deadline)) throw new GraphProjectionNotReadyException("OUTBOX_TIMEOUT");
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new GraphProjectionNotReadyException("OUTBOX_INTERRUPTED");
            }
        }
    }

    private record States(long pending, long dead) {}
}
