package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.graphprojection.EventGraphExportHandle;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotPage;
import dev.vlfors.chainnews.graph.internal.adapter.messaging.GraphProjectionTopics;
import dev.vlfors.chainnews.graph.internal.adapter.messaging.KafkaReplayProgress;
import dev.vlfors.chainnews.graph.internal.adapter.persistence.JdbcGraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.adapter.persistence.JdbcProjectionNotificationBarrier;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionInboxStore;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import dev.vlfors.chainnews.graph.internal.application.projection.HypothesisSnapshots;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import dev.vlfors.chainnews.graph.internal.application.rebuild.FinishGraphReplay;
import dev.vlfors.chainnews.graph.internal.application.rebuild.GraphRebuildLeaseException;
import dev.vlfors.chainnews.graph.internal.application.rebuild.RebuildGraphProjection;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExportHandle;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationPage;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionNotificationBarrier;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.types.Entity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class GraphRebuildIT {
    private static final Instant NOW = Instant.parse("2026-03-01T00:00:00Z");
    private static final UUID SOURCE = id(1), TARGET = id(2), OTHER = id(3);
    private static final UUID ARTICLE = id(10), ENTITY = id(20);

    @Autowired
    GraphProjectionStore graph;

    @Autowired
    KafkaReplayProgress kafkaReplay;

    @Autowired
    GraphProjectionTopics projectionTopics;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    ProjectionInboxStore inbox;

    @Autowired
    Driver driver;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    private JdbcGraphRebuildStore rebuilds;
    private long replayRemaining;
    private final ReplayProgress replay = new ReplayProgress() {
        @Override
        public ReplayTarget capture() {
            return TARGET_OFFSETS;
        }

        @Override
        public long remaining(ReplayTarget target) {
            assertThat(target).isEqualTo(TARGET_OFFSETS);
            return replayRemaining;
        }
    };
    private static final ReplayProgress.ReplayTarget TARGET_OFFSETS = new ReplayProgress.ReplayTarget(
            Map.of("event-graph-snapshot.changed.v1/0", 5L, "relation.accepted.v1/0", 2L));

    @BeforeEach
    void reset() {
        resetState();
        graph.clearOwnedSubgraph();
        try (var session = driver.session()) {
            session.run("MATCH (n:ForeignFixture) DETACH DELETE n").consume();
        }
        rebuilds = new JdbcGraphRebuildStore(jdbc, mapper, Duration.ofMinutes(10));
        replayRemaining = 0;
    }

    @AfterEach
    void restoreReadiness() {
        resetState();
    }

    @Test
    void repeatedRebuildOfSameSnapshotGivesSameGraphIndependentOfOrderAndKeepsForeignNodes() {
        try (var session = driver.session()) {
            session.run("CREATE (:ForeignFixture {name:'not chainnews'})").consume();
        }
        var events = List.of(snapshot(SOURCE), snapshot(TARGET), snapshot(OTHER));
        var relations = List.of(
                relation(id(100), SOURCE, TARGET, "CAUSES"), relation(id(101), TARGET, OTHER, "CONTRIBUTES_TO"));

        var first = rebuild(events, relations, 2, UnaryOperator.identity()).rebuild(2);
        var firstGraph = dump();
        assertThat(readiness()).isEqualTo("REPLAYING");
        var second = rebuild(events, relations, 3, list -> new ArrayList<>(list).reversed())
                .rebuild(3);
        assertThat(finish().check().status()).isEqualTo(FinishGraphReplay.Status.READY);

        assertThat(first.events()).isEqualTo(3);
        assertThat(first.relations()).isEqualTo(2);
        assertThat(dump()).isEqualTo(firstGraph).isNotEmpty();
        assertThat(firstGraph).anyMatch(row -> row.startsWith("CAUSES " + SOURCE));
        try (var session = driver.session()) {
            assertThat(session.run("MATCH (n:ForeignFixture) RETURN count(n) AS c")
                            .single()
                            .get("c")
                            .asLong())
                    .isOne();
        }
        assertThat(readiness()).isEqualTo("READY");
        assertThat(runStatus(first.runId())).isEqualTo("FAILED:REPLAY_SUPERSEDED");
        assertThat(runStatus(second.runId())).isEqualTo("COMPLETED:");
        assertThat(jdbc.sql(
                                "SELECT events_watermark || ' ' || relations_watermark FROM graph_rebuild_runs WHERE run_id=:id")
                        .param("id", first.runId())
                        .query(String.class)
                        .single())
                .isEqualTo("wm-events wm-relations");
        assertThat(jdbc.sql("SELECT count(*) FROM graph_rebuild_pages WHERE run_id=:id")
                        .param("id", first.runId())
                        .query(Long.class)
                        .single())
                .isEqualTo(4); // events 2+1, relations 2, empty mediated-path snapshot
    }

    @Test
    void rebuildMatchesTheLiveSnapshotAndASecondRebuildDoesNotChangeIt() {
        var reviewed = Instant.parse("2026-01-03T00:00:00Z");
        var decided = reviewed.plusSeconds(60);
        var llm = id(200);
        var policy = id(201);
        var pending = id(202);
        var untouched = id(203);
        var hypotheses = List.of(
                hypothesis(llm, SOURCE, TARGET, "LLM", "ACCEPTED", "ACCEPT", "CONTRIBUTES_TO", decided),
                hypothesis(policy, TARGET, OTHER, "POLICY", "DEFERRED", "DEFER", null, decided),
                hypothesis(pending, SOURCE, OTHER, "POLICY", "DEFERRED", "DEFER", null, reviewed.minusSeconds(60)),
                hypothesis(untouched, OTHER, SOURCE, "POLICY", "DEFERRED", "DEFER", null, decided));
        var reviews = List.of(
                review(llm, "LLM_ACCEPT", reviewed, false),
                review(policy, "LLM_ACCEPT", reviewed, false),
                review(pending, "LLM_UNRESOLVED", reviewed, true));
        var events = List.of(snapshot(SOURCE), snapshot(TARGET), snapshot(OTHER));
        var projector = new ProjectGraphChanges(graph);
        events.forEach(projector::event);
        var reviewByHypothesis = new HashMap<UUID, CausalModelReviewExport.Item>();
        reviews.forEach(item -> reviewByHypothesis.put(item.hypothesisId(), item));
        hypotheses.forEach(item ->
                projector.hypothesis(HypothesisSnapshots.assemble(item, reviewByHypothesis.get(item.hypothesisId()))));
        var live = hypothesisRows();

        rebuild(events, List.of(), 10, UnaryOperator.identity(), () -> reviews, () -> hypotheses)
                .rebuild(10);
        assertThat(hypothesisRows()).isEqualTo(live);
        rebuild(events, List.of(), 10, UnaryOperator.identity(), () -> reviews, () -> hypotheses)
                .rebuild(10);
        assertThat(hypothesisRows()).isEqualTo(live);

        try (var session = driver.session()) {
            var unresolved = session.run("""
                    MATCH (h:CausalHypothesis) WHERE h.llmOutcome = 'LLM_UNRESOLVED'
                    RETURN h.status AS status, h.modelTier AS tier, h.decisionOutcome AS decision
                    """).single();
            assertThat(unresolved.get("status").asString()).isEqualTo("PENDING_SOL");
            assertThat(unresolved.get("tier").asString()).isEqualTo("TERRA");
            assertThat(unresolved.get("decision").asString()).isEqualTo("DEFER");
            assertThat(session.run("""
                    MATCH (h:CausalHypothesis {hypothesisId:$id})
                    RETURN h.modelTier IS NULL AS noTier, h.llmOutcome IS NULL AS noLlm, h.reviewCount AS reviews,
                           h.status AS status
                    """, Map.of("id", untouched.toString())).single())
                    .satisfies(row -> {
                        assertThat(row.get("noTier").asBoolean()).isTrue();
                        assertThat(row.get("noLlm").asBoolean()).isTrue();
                        assertThat(row.get("reviews").asLong()).isZero();
                        assertThat(row.get("status").asString()).isEqualTo("DEFERRED");
                    });
            assertThat(session.run("""
                    MATCH (h:CausalHypothesis)
                    WHERE h.rationale IS NOT NULL OR h.reviewId IS NOT NULL OR h.reviewedAt IS NOT NULL
                       OR h.relationType IS NOT NULL OR h.evidenceIds IS NOT NULL OR h.sourceEventId IS NOT NULL
                       OR h.mechanismStatus IS NOT NULL OR h.temporalBasis IS NOT NULL
                    RETURN count(h) AS count
                    """).single().get("count").asLong()).isZero();
        }
    }

    @Test
    void danglingRelationEndpointFailsRunAndBlocksOnlineProjection() {
        var dangling = relation(id(100), SOURCE, id(404), "CAUSES");

        assertThatThrownBy(() -> rebuild(List.of(snapshot(SOURCE)), List.of(dangling), 10, UnaryOperator.identity())
                        .rebuild(10))
                .isInstanceOf(IllegalStateException.class);

        assertThat(readiness()).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT status || ':' || error_code FROM graph_rebuild_runs")
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED:REBUILD_FAILED");
        assertThatThrownBy(() -> inbox.receive(UUID.randomUUID(), "EVENT", SOURCE, 1, "1".repeat(64), NOW))
                .isInstanceOf(GraphProjectionNotReadyException.class);

        rebuild(List.of(snapshot(SOURCE)), List.of(), 10, UnaryOperator.identity())
                .rebuild(10);
        assertThat(readiness()).isEqualTo("REPLAYING");
        finish().check();
        assertThat(readiness()).isEqualTo("READY");
    }

    @Test
    void replayingResumesOnlineProjectionAndTurnsReadyOnlyAfterReachingTarget() {
        var run = rebuild(List.of(snapshot(SOURCE)), List.of(), 10, UnaryOperator.identity())
                .rebuild(10);
        replayRemaining = 3;

        assertThat(readiness()).isEqualTo("REPLAYING");
        assertThat(inbox.receive(UUID.randomUUID(), "EVENT", SOURCE, 2, "2".repeat(64), NOW))
                .isEqualTo(ProjectionInboxStore.Receipt.NEW);
        assertThat(finish().check()).isEqualTo(new FinishGraphReplay.Outcome(FinishGraphReplay.Status.REPLAYING, 3));
        assertThat(readiness()).isEqualTo("REPLAYING");
        assertThat(rebuilds.replaying().orElseThrow().target()).isEqualTo(TARGET_OFFSETS);

        replayRemaining = 0;
        assertThat(finish().check().status()).isEqualTo(FinishGraphReplay.Status.READY);
        assertThat(readiness()).isEqualTo("READY");
        assertThat(runStatus(run.runId())).isEqualTo("COMPLETED:");
        assertThat(finish().check().status()).isEqualTo(FinishGraphReplay.Status.IDLE);
    }

    @Test
    void leaseAdmitsSingleWriterAndExpiredLeaseIsFencedOff() {
        var holder = rebuilds.acquire(NOW);
        assertThatThrownBy(() -> rebuilds.acquire(NOW.plusSeconds(60))).isInstanceOf(GraphRebuildLeaseException.class);

        var successor = rebuilds.acquire(NOW.plus(Duration.ofMinutes(11)));

        assertThatThrownBy(() -> rebuilds.recordPage(holder, GraphRebuildStore.Phase.EVENTS, 0, 0, "a".repeat(64), NOW))
                .isInstanceOf(GraphRebuildLeaseException.class);
        rebuilds.fail(holder, "LATE", NOW.plus(Duration.ofMinutes(12)));
        assertThat(readiness()).isEqualTo("REBUILDING");
        assertThat(jdbc.sql("SELECT error_code FROM graph_rebuild_runs WHERE run_id=:id")
                        .param("id", holder)
                        .query(String.class)
                        .single())
                .isEqualTo("LEASE_EXPIRED");

        rebuilds.startReplay(successor, 0, 0, TARGET_OFFSETS, NOW.plus(Duration.ofMinutes(12)));
        assertThat(rebuilds.markReady(holder, NOW.plus(Duration.ofMinutes(13)))).isFalse();
        assertThat(readiness()).isEqualTo("REPLAYING");
        assertThat(rebuilds.markReady(successor, NOW.plus(Duration.ofMinutes(13))))
                .isTrue();
        assertThat(readiness()).isEqualTo("READY");
    }

    @Test
    void notificationBarrierWaitsOnlyForRowsRecordedDuringTheRebuild() {
        var barrier = new JdbcProjectionNotificationBarrier(jdbc, projectionTopics, Duration.ofMillis(300));
        // A fixed past window: other tests leave PENDING graph rows (no outbox relay in the test profile).
        var since = Instant.parse("2001-01-01T00:00:00Z");
        var until = since.plusSeconds(60);
        var rows = new ArrayList<UUID>();
        try {
            rows.add(outbox(
                    "EVENT_GRAPH_SNAPSHOT", "event-graph-snapshot.changed.v1", "DEAD", since.minusSeconds(3600)));
            rows.add(outbox("EVENT_RELATION", "relation.accepted.v1", "PENDING", since.minusSeconds(3600)));
            barrier.awaitPublished(since, until); // history before the rebuild is in the exports

            rows.add(outbox("EVENT_RELATION", "relation.accepted.v1", "PUBLISHED", since.plusSeconds(1)));
            barrier.awaitPublished(since, until);

            rows.add(
                    outbox("EVENT_GRAPH_SNAPSHOT", "event-graph-snapshot.changed.v1", "PENDING", since.plusSeconds(2)));
            assertThatThrownBy(() -> barrier.awaitPublished(since, until))
                    .isInstanceOf(GraphProjectionNotReadyException.class)
                    .hasMessageContaining("OUTBOX_TIMEOUT");

            rows.add(outbox("EVENT_RELATION", "relation.revoked.v1", "DEAD", since.plusSeconds(3)));
            assertThatThrownBy(() -> barrier.awaitPublished(since, until))
                    .isInstanceOf(GraphProjectionNotReadyException.class)
                    .hasMessageContaining("OUTBOX_DEAD");
        } finally {
            rows.forEach(row -> jdbc.sql("DELETE FROM outbox_events WHERE event_id=:id")
                    .param("id", row)
                    .update());
        }
    }

    @Test
    void notificationBarrierWaitsForHypothesisNotifications() {
        var barrier = new JdbcProjectionNotificationBarrier(jdbc, projectionTopics, Duration.ofMillis(300));
        var since = Instant.parse("2002-01-01T00:00:00Z");
        var until = since.plusSeconds(60);
        var topics = Map.of(
                "CAUSAL_MODEL_REVIEW",
                "causal-model-review.completed.v1",
                "CAUSAL_DECISION",
                "causal-decision.completed.v1");
        for (var entry : topics.entrySet()) {
            var row = outbox(entry.getKey(), entry.getValue(), "PENDING", since.plusSeconds(1));
            try {
                assertThatThrownBy(() -> barrier.awaitPublished(since, until))
                        .isInstanceOf(GraphProjectionNotReadyException.class)
                        .hasMessageContaining("OUTBOX_TIMEOUT");
            } finally {
                jdbc.sql("DELETE FROM outbox_events WHERE event_id=:id")
                        .param("id", row)
                        .update();
            }
        }
    }

    @Test
    void notificationBarrierWaitsForMediatedPathChangesRecordedAfterSnapshot() {
        var barrier = new JdbcProjectionNotificationBarrier(jdbc, projectionTopics, Duration.ZERO);
        var since = Instant.parse("2003-01-01T00:00:00Z");
        var until = since.plusSeconds(60);
        var unrelated = outbox("MEDIATED_CAUSAL_PATH", "unrelated.changed.v1", "DEAD", since.plusSeconds(1));
        try {
            barrier.awaitPublished(since, until);
            var pending =
                    outbox("MEDIATED_CAUSAL_PATH", "mediated-causal-path.changed.v1", "PENDING", since.plusSeconds(2));
            try {
                assertThatThrownBy(() -> barrier.awaitPublished(since, until))
                        .isInstanceOf(GraphProjectionNotReadyException.class)
                        .hasMessageContaining("OUTBOX_TIMEOUT");
                jdbc.sql("UPDATE outbox_events SET status='PUBLISHED', published_at=created_at WHERE event_id=:id")
                        .param("id", pending)
                        .update();
                barrier.awaitPublished(since, until);
            } finally {
                jdbc.sql("DELETE FROM outbox_events WHERE event_id=:id")
                        .param("id", pending)
                        .update();
            }
        } finally {
            jdbc.sql("DELETE FROM outbox_events WHERE event_id=:id")
                    .param("id", unrelated)
                    .update();
        }
    }

    @Test
    void replayCoversEveryGraphListenerTopic() {
        var subscribed = listeners.getListenerContainers().stream()
                .filter(container -> "chainnews-graph-v1".equals(container.getGroupId()))
                .flatMap(container ->
                        Arrays.stream(container.getContainerProperties().getTopics()))
                .collect(Collectors.toSet());
        assertThat(subscribed)
                .contains(
                        "mediated-causal-path.changed.v1",
                        "causal-decision.completed.v1",
                        "causal-model-review.completed.v1",
                        "causal-model-review.pending-sol.v1");
        assertThat(kafkaReplay.lagByTopic().keySet()).isEqualTo(subscribed);
    }

    private UUID outbox(String aggregateType, String topic, String status, Instant createdAt) {
        var id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, aggregate_version, event_type, topic,
                    partition_key, correlation_id, schema_version, payload, status, attempt_count, available_at,
                    created_at, published_at)
                VALUES (:id, :type, :id, 1, 'graph-barrier-it', :topic, :key, :id, 1, '{}'::jsonb, :status,
                    0, :at, :at, CASE WHEN :status = 'PUBLISHED' THEN CAST(:at AS TIMESTAMPTZ) END)
                """)
                .param("id", id)
                .param("type", aggregateType)
                .param("topic", topic)
                .param("key", id.toString())
                .param("status", status)
                .param("at", createdAt.atOffset(ZoneOffset.UTC))
                .update();
        return id;
    }

    private RebuildGraphProjection rebuild(
            List<EventGraphSnapshot> events,
            List<EventRelationView> relations,
            int pageSize,
            UnaryOperator<List<?>> order) {
        return rebuild(events, relations, pageSize, order, List::of, List::of);
    }

    private RebuildGraphProjection rebuild(
            List<EventGraphSnapshot> events,
            List<EventRelationView> relations,
            int pageSize,
            UnaryOperator<List<?>> order,
            CausalModelReviewExport reviews,
            RelationHypothesisExport hypotheses) {
        var eventExport = new EventGraphSnapshotExport() {
            @Override
            public EventGraphExportHandle open() {
                return new EventGraphExportHandle("events", "wm-events", NOW, NOW.plusSeconds(600));
            }

            @SuppressWarnings("unchecked")
            @Override
            public EventGraphSnapshotPage read(String exportId, String cursor, int size) {
                var page = page(events, cursor, size);
                return new EventGraphSnapshotPage(
                        exportId,
                        "wm-events",
                        (List<EventGraphSnapshot>) order.apply(page.items()),
                        "a".repeat(64),
                        page.next());
            }

            @Override
            public void close(String exportId) {}
        };
        var relationExport = new ActiveEventRelationExport() {
            @Override
            public ActiveEventRelationExportHandle open() {
                return new ActiveEventRelationExportHandle("relations", "wm-relations", NOW, NOW.plusSeconds(600));
            }

            @SuppressWarnings("unchecked")
            @Override
            public ActiveEventRelationPage read(String exportId, String cursor, int size) {
                var page = page(relations, cursor, size);
                return new ActiveEventRelationPage(
                        exportId,
                        "wm-relations",
                        (List<EventRelationView>) order.apply(page.items()),
                        "b".repeat(64),
                        page.next());
            }

            @Override
            public void close(String exportId) {}
        };
        return new RebuildGraphProjection(
                eventExport,
                relationExport,
                graph,
                new ProjectGraphChanges(graph),
                rebuilds,
                replay,
                () -> NOW,
                ProjectionNotificationBarrier.NO_OP,
                reviews,
                hypotheses);
    }

    private static RelationHypothesisExport.Item hypothesis(
            UUID id,
            UUID source,
            UUID target,
            String authority,
            String status,
            String outcome,
            String accepted,
            Instant updatedAt) {
        return new RelationHypothesisExport.Item(
                id,
                UUID.nameUUIDFromBytes(("c-" + id).getBytes()),
                source,
                target,
                "SEARCH",
                "ACCEPT".equals(outcome),
                4,
                "a".repeat(64),
                "SUPPORTED",
                UUID.nameUUIDFromBytes(("d-" + id).getBytes()),
                2,
                status,
                outcome,
                authority,
                List.of("TEMPORAL_INDETERMINATE"),
                "CONTRIBUTES_TO",
                accepted,
                updatedAt);
    }

    private static CausalModelReviewExport.Item review(
            UUID hypothesisId, String outcome, Instant reviewedAt, boolean pendingSol) {
        return new CausalModelReviewExport.Item(
                UUID.nameUUIDFromBytes(("r-" + hypothesisId).getBytes()),
                hypothesisId,
                UUID.nameUUIDFromBytes(("c-" + hypothesisId).getBytes()),
                null,
                null,
                "TERRA",
                "terra-model",
                "b".repeat(64),
                2,
                outcome,
                "CONTRIBUTES_TO",
                0.8,
                List.of("TEMPORAL_INDETERMINATE"),
                List.of("SUPPORTED"),
                List.of(),
                List.of("evidence"),
                "EXPLICIT_RELATION_CLAIM",
                "PARTIALLY_GROUNDED",
                "MATERIAL",
                "Article states the link.",
                reviewedAt,
                pendingSol);
    }

    private List<String> hypothesisRows() {
        try (var session = driver.session()) {
            return session.run("""
                    MATCH (h:CausalHypothesis {projectionOwner:'chainnews'})
                    RETURN h.hypothesisId AS id, h
                    ORDER BY h.hypothesisId
                    """)
                    .list(row -> row.get("id").asString() + " "
                            + properties(row.get("h").asNode()));
        }
    }

    private FinishGraphReplay finish() {
        return new FinishGraphReplay(rebuilds, replay, () -> NOW);
    }

    private String runStatus(UUID runId) {
        return jdbc.sql("SELECT status || ':' || coalesce(error_code, '') FROM graph_rebuild_runs WHERE run_id=:id")
                .param("id", runId)
                .query(String.class)
                .single();
    }

    private static <T> Page<T> page(List<T> all, String cursor, int size) {
        int from = cursor == null ? 0 : Integer.parseInt(cursor);
        int to = Math.min(all.size(), from + size);
        return new Page<>(all.subList(from, to), to < all.size() ? Integer.toString(to) : null);
    }

    private record Page<T>(List<T> items, String next) {}

    /** Every owned node and edge with business properties; technical {@code projectedAt} is excluded. */
    private List<String> dump() {
        try (var session = driver.session()) {
            var nodes = session.run("MATCH (n {projectionOwner:'chainnews'}) RETURN labels(n) AS labels, n")
                    .list(row -> row.get("labels").asList() + " "
                            + properties(row.get("n").asNode()));
            var edges = session.run("""
                    MATCH (a {projectionOwner:'chainnews'})-[r]->(b {projectionOwner:'chainnews'})
                    RETURN type(r) AS type, coalesce(a.eventId, a.articleId, a.sourceKey) AS from,
                           coalesce(b.eventId, b.entityId, b.articleId) AS to, r
                    """)
                    .list(row -> row.get("type").asString() + " "
                            + row.get("from").asString() + "->" + row.get("to").asString() + " "
                            + properties(row.get("r").asRelationship()));
            var all = new ArrayList<String>(nodes);
            all.addAll(edges);
            all.sort(null);
            return all;
        }
    }

    private static String properties(Entity entity) {
        var values = new TreeMap<String, Object>(entity.asMap());
        values.remove("projectedAt");
        return values.toString();
    }

    private void resetState() {
        jdbc.sql("UPDATE graph_projection_state SET readiness='READY', rebuild_run_id=NULL WHERE singleton")
                .update();
        jdbc.sql("DELETE FROM graph_rebuild_pages").update();
        jdbc.sql("DELETE FROM graph_rebuild_runs").update();
    }

    private String readiness() {
        return jdbc.sql("SELECT readiness FROM graph_projection_state WHERE singleton")
                .query(String.class)
                .single();
    }

    private static EventGraphSnapshot snapshot(UUID eventId) {
        var mention = UUID.nameUUIDFromBytes(("mention-" + eventId).getBytes());
        return new EventGraphSnapshot(
                new EventGraphSnapshot.EventNode(
                        eventId,
                        "MARKET_MOVEMENT",
                        "OCCURRED",
                        Instant.parse("2026-01-01T00:00:00Z"),
                        null,
                        "DAY",
                        null,
                        null,
                        1,
                        1),
                List.of(new EventGraphSnapshot.EntityNode(ENTITY, "ORGANIZATION", "Shared entity", 1)),
                List.of(new EventGraphSnapshot.ArticleNode(
                        ARTICLE,
                        "https://example.test/shared",
                        "Shared article",
                        Instant.parse("2026-01-01T01:00:00Z"),
                        "en",
                        "example")),
                List.of(new EventGraphSnapshot.SourceNode("example", "Example")),
                List.of(new EventGraphSnapshot.ReportEdge(ARTICLE, eventId, List.of(mention))),
                List.of(new EventGraphSnapshot.MentionEdge(ARTICLE, ENTITY, mention, eventId, "ACTOR")),
                1,
                ProjectGraphChanges.sha256("snapshot-" + eventId));
    }

    private static EventRelationView relation(UUID relationId, UUID source, UUID target, String type) {
        return new EventRelationView(
                relationId,
                1,
                UUID.nameUUIDFromBytes(("h-" + relationId).getBytes()),
                source,
                target,
                type,
                "ACTIVE",
                UUID.nameUUIDFromBytes(("d-" + relationId).getBytes()),
                1,
                UUID.nameUUIDFromBytes(("a-" + relationId).getBytes()),
                0.81,
                EventRelationView.SCORE_KIND,
                "scoring-v1",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                null,
                null);
    }

    private static UUID id(int value) {
        return UUID.fromString("50000000-0000-0000-0000-%012d".formatted(value));
    }
}
