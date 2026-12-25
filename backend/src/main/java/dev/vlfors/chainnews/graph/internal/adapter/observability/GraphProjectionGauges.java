package dev.vlfors.chainnews.graph.internal.adapter.observability;

import dev.vlfors.chainnews.graph.internal.adapter.messaging.KafkaReplayProgress;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Periodically samples readiness, inbox backlog and Kafka consumer lag into gauges. Scrapes and
 * health checks read the last sample, so neither blocks on Kafka. Labels: readiness state (4 values)
 * and the configured graph topic (4 values).
 */
@Component
public class GraphProjectionGauges {
    static final List<String> STATES = List.of("READY", "REBUILDING", "REPLAYING", "FAILED");
    private static final Logger log = LoggerFactory.getLogger(GraphProjectionGauges.class);

    private final JdbcClient jdbc;
    private final ObjectProvider<KafkaReplayProgress> kafka;
    private final MeterRegistry registry;
    private final GraphProjectionStore graph;
    private final AtomicReference<String> readiness = new AtomicReference<>("UNKNOWN");
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong nodes = new AtomicLong();
    private final AtomicLong edges = new AtomicLong();
    private final Map<String, AtomicLong> lag = new ConcurrentHashMap<>();
    private final AtomicReference<Lag> lastLag = new AtomicReference<>(new Lag(Map.of(), null));

    public GraphProjectionGauges(
            JdbcClient jdbc,
            ObjectProvider<KafkaReplayProgress> kafka,
            MeterRegistry registry,
            GraphProjectionStore graph) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.registry = registry;
        this.graph = graph;
        STATES.forEach(state -> Gauge.builder(
                        "graph_projection_readiness", readiness, current -> state.equals(current.get()) ? 1 : 0)
                .description("1 for the current graph readiness state")
                .tag("state", state)
                .register(registry));
        Gauge.builder("graph_projection_inbox_pending", pending, AtomicLong::get)
                .description("Received but not completed graph deliveries")
                .register(registry);
        Gauge.builder("graph_projection_owned_nodes", nodes, AtomicLong::get)
                .description("Nodes owned by the ChainNews projection")
                .register(registry);
        Gauge.builder("graph_projection_owned_edges", edges, AtomicLong::get)
                .description("Edges between ChainNews-owned nodes")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${chainnews.graph.observability.sample-delay:PT15S}")
    public void sample() {
        try {
            readiness.set(jdbc.sql("SELECT readiness FROM graph_projection_state WHERE singleton")
                    .query(String.class)
                    .single());
            pending.set(jdbc.sql("SELECT count(*) FROM graph_projection_inbox WHERE status IN ('RECEIVED','RETRY')")
                    .query(Long.class)
                    .single());
        } catch (RuntimeException failure) {
            log.warn("Graph projection state sample failed: {}", failure.toString());
        }
        try {
            var counts = graph.countOwned();
            nodes.set(counts.nodes());
            edges.set(counts.edges());
        } catch (RuntimeException failure) {
            log.warn("Graph owned counts sample failed: {}", failure.toString());
        }
        var progress = kafka.getIfAvailable();
        if (progress == null) return;
        try {
            var byTopic = progress.lagByTopic();
            byTopic.forEach((topic, behind) ->
                    lag.computeIfAbsent(topic, this::lagGauge).set(behind));
            lastLag.set(new Lag(Map.copyOf(byTopic), Instant.now()));
        } catch (RuntimeException failure) {
            log.warn("Graph consumer lag sample failed: {}", failure.toString());
        }
    }

    /** Last successful consumer-lag sample; empty when the graph consumer is disabled or unsampled. */
    public Lag lag() {
        return lastLag.get();
    }

    private AtomicLong lagGauge(String topic) {
        var value = new AtomicLong();
        Gauge.builder("graph_projection_lag", value, AtomicLong::get)
                .strongReference(true)
                .description("Messages the graph consumer group has not committed yet")
                .tag("topic", topic)
                .register(registry);
        return value;
    }

    public record Lag(Map<String, Long> messagesByTopic, Instant sampledAt) {}
}
