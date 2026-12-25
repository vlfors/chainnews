package dev.vlfors.chainnews.graph.internal.adapter.observability;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionHealth;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Graph readiness and freshness: UP only when READY. Details are bounded operational values
 * (counts, timestamps, watermarks, consumer lag per topic); no Event or relation identifiers or text.
 */
@Component("graphProjectionHealth")
public class GraphProjectionHealthIndicator implements HealthIndicator {
    private final JdbcClient jdbc;
    private final GraphProjectionGauges gauges;
    private final GraphProjectionHealth projectionHealth;

    public GraphProjectionHealthIndicator(
            JdbcClient jdbc, GraphProjectionGauges gauges, GraphProjectionHealth projectionHealth) {
        this.jdbc = jdbc;
        this.gauges = gauges;
        this.projectionHealth = projectionHealth;
    }

    @Override
    public Health health() {
        var state = projectionHealth.snapshot();
        var lag = gauges.lag();
        var builder = state.ready() ? Health.up() : Health.outOfService();
        builder.withDetail("readiness", state.readiness())
                .withDetail("lastSuccessAt", nullable(state.lastSuccessAt()))
                .withDetail("pending", state.pending())
                .withDetail("oldestPendingAt", nullable(state.oldestPendingAt()))
                .withDetail("consumerLag", lag.messagesByTopic())
                .withDetail("consumerLagSampledAt", nullable(lag.sampledAt()));
        lastRebuild().ifPresent(rebuild -> builder.withDetail("lastRebuild", rebuild));
        return builder.build();
    }

    private Optional<Map<String, Object>> lastRebuild() {
        return jdbc.sql("""
                SELECT status, error_code, started_at, replay_started_at, finished_at, event_count, relation_count,
                       events_watermark, relations_watermark
                FROM graph_rebuild_runs ORDER BY started_at DESC LIMIT 1
                """)
                .query((row, n) -> {
                    var run = new LinkedHashMap<String, Object>();
                    run.put("status", row.getString("status"));
                    run.put("errorCode", nullable(row.getString("error_code")));
                    run.put("startedAt", nullable(row.getObject("started_at", OffsetDateTime.class)));
                    run.put("replayStartedAt", nullable(row.getObject("replay_started_at", OffsetDateTime.class)));
                    run.put("finishedAt", nullable(row.getObject("finished_at", OffsetDateTime.class)));
                    run.put("events", nullable(row.getObject("event_count")));
                    run.put("relations", nullable(row.getObject("relation_count")));
                    run.put("eventsWatermark", nullable(row.getString("events_watermark")));
                    run.put("relationsWatermark", nullable(row.getString("relations_watermark")));
                    return (Map<String, Object>) run;
                })
                .optional();
    }

    /** Health details reject null values. */
    private static Object nullable(Object value) {
        return value == null ? "none" : value instanceof Number ? value : value.toString();
    }
}
