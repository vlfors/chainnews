package dev.vlfors.chainnews.graph.internal.adapter.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Bounded-cardinality graph metrics. Labels are message type (EVENT/RELATION), outcome codes,
 * rebuild phases and replay statuses; Event and relation IDs and payload text are never labels.
 */
@Component
public class GraphProjectionTelemetry {
    private final MeterRegistry registry;

    public GraphProjectionTelemetry(MeterRegistry registry) {
        this.registry = registry;
    }

    /**
     * One processed delivery. {@code outcome} is a {@code ProjectionResult} name or one of
     * ALREADY_COMPLETED, NOT_READY, CONTRACT, MISSING_ENDPOINT, TRANSIENT.
     */
    public void message(String type, String outcome, Duration latency) {
        registry.counter("graph_projection_messages", "type", type, "outcome", outcome)
                .increment();
        if ("TRANSIENT".equals(outcome) || "NOT_READY".equals(outcome) || "MISSING_ENDPOINT".equals(outcome)) {
            registry.counter("graph_projection_retries", "type", type, "reason", outcome)
                    .increment();
        }
        Timer.builder("graph_projection_latency")
                .tag("type", type)
                .register(registry)
                .record(latency);
    }

    /** One rebuild attempt; {@code outcome} is REPLAYING on success or a failure code. */
    public void rebuild(String outcome, Duration duration) {
        registry.counter("graph_rebuild_runs", "outcome", outcome).increment();
        Timer.builder("graph_rebuild_duration")
                .tag("outcome", outcome)
                .register(registry)
                .record(duration);
    }

    public void rebuildItems(String phase, long count) {
        registry.counter("graph_rebuild_items", "phase", phase).increment(count);
    }

    /** A replay leaving REPLAYING: READY or SUPERSEDED. */
    public void replay(String status) {
        registry.counter("graph_replay_finished", "status", status).increment();
    }
}
