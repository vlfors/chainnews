package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import dev.vlfors.chainnews.TestcontainersConfiguration;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionNotificationBarrier;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import dev.vlfors.chainnews.events.graphprojection.EventGraphExportHandle;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotChanged;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotPage;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotReader;
import dev.vlfors.chainnews.graph.internal.adapter.observability.GraphProjectionHealthIndicator;
import dev.vlfors.chainnews.graph.internal.adapter.observability.GraphProjectionTelemetry;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionInboxStore;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphEndpointMissingException;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.graph.internal.application.rebuild.FinishGraphReplay;
import dev.vlfors.chainnews.graph.internal.application.rebuild.RebuildGraphProjection;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExportHandle;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationPage;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationReader;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPathReader;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.neo4j.driver.types.Entity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stage-4 acceptance: the real consumer, inbox, Neo4j store and rebuild run against an in-memory
 * PostgreSQL fixture published through the graph's public upstream contracts only.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class GraphProjectionAcceptanceIT {
    private static final Instant NOW = Instant.parse("2026-04-01T00:00:00Z");

    @Autowired
    GraphProjectionStore graph;

    @Autowired
    ProjectionInboxStore inbox;

    @Autowired
    GraphRebuildStore rebuilds;

    @Autowired
    GraphProjectionHealthIndicator health;

    @Autowired
    Driver driver;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    private final Map<UUID, List<EventGraphSnapshot>> eventVersions = new LinkedHashMap<>();
    private final Map<UUID, List<EventRelationView>> relationVersions = new LinkedHashMap<>();
    private final Map<UUID, List<MediatedCausalPath>> pathVersions = new LinkedHashMap<>();
    private final Map<UUID, RelationHypothesisExport.Item> hypothesisRows = new LinkedHashMap<>();
    private final Map<UUID, CausalModelReviewExport.Item> reviewRows = new LinkedHashMap<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private Map<HypothesisClaimQuotes.Pair, List<GraphProjectionStore.ClaimQuote>> claimQuotes = Map.of();
    private GraphProjectionConsumer consumer;

    @BeforeEach
    void reset() {
        resetState();
        graph.clearOwnedSubgraph();
        graph.ensureSchema();
        hypothesisRows.clear();
        reviewRows.clear();
        pathVersions.clear();
        claimQuotes = Map.of();
        consumer = new GraphProjectionConsumer(
                events,
                relations,
                paths,
                hypothesisExport,
                reviewExport,
                new ProjectGraphChanges(graph),
                inbox,
                Instant::now,
                mapper,
                new GraphProjectionTelemetry(meters),
                pairs -> claimQuotes);
    }

    @AfterEach
    void restore() {
        resetState();
    }

    @Test
    void acceptedRelationIsProjectedOnceWithDecisionAndScoreAndWaitsForItsEndpoint() {
        var source = event();
        var target = UUID.randomUUID();
        var relation = relationVersion(UUID.randomUUID(), 1, source, target, "CAUSES", "ACTIVE");

        var accepted = relationMessage(relation);
        assertThatThrownBy(() -> consumer.relationChanged(accepted)).isInstanceOf(GraphEndpointMissingException.class);
        event(target);
        consumer.relationChanged(accepted);
        consumer.relationChanged(accepted);

        assertThat(edges(relation.relationId()))
                .containsExactly("CAUSES " + source + "->" + target + " v1 decision=" + relation.decisionId()
                        + " 0.81 POLICY_SUPPORT_SCORE");
        assertThat(count("RELATION", "MISSING_ENDPOINT")).isEqualTo(1);
        assertThat(count("RELATION", "APPLIED")).isEqualTo(1);
        assertThat(count("RELATION", "ALREADY_COMPLETED")).isEqualTo(1);
        assertThat(meters.getMeters())
                .allSatisfy(meter -> assertThat(meter.getId().getTags())
                        .allSatisfy(tag -> assertThat(tag.getValue())
                                .doesNotContain(
                                        source.toString(), relation.relationId().toString())));
    }

    @Test
    void relationOvertakingItsEventNotificationProjectsTheCommittedEndpoint() {
        var source = event();
        var target = UUID.randomUUID();
        committed(target); // committed in PostgreSQL, notification still in flight
        var relation = relationVersion(UUID.randomUUID(), 1, source, target, "CONTRIBUTES_TO", "ACTIVE");

        consumer.relationChanged(relationMessage(relation));

        assertThat(edges(relation.relationId()))
                .singleElement()
                .asString()
                .startsWith("CONTRIBUTES_TO " + source + "->" + target + " v1");
        assertThat(count("RELATION", "APPLIED")).isEqualTo(1);
        assertThat(count("RELATION", "MISSING_ENDPOINT")).isZero();
    }

    @Test
    void mediatedPathLifecycleProjectsAndRevokesWithoutCreatingCompressedRelation() {
        var source = event();
        var target = event();
        var id = UUID.randomUUID();
        var active = pathVersion(id, 1, source, target, MediatedCausalPath.Status.ACTIVE);

        consumer.mediatedPathChanged(pathMessage(active));
        consumer.mediatedPathChanged(pathMessage(active));

        try (var session = driver.session()) {
            assertThat(session.run(
                                    "MATCH (p:CausalPath {pathId:$id}) RETURN count(p) AS count",
                                    Map.of("id", id.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isOne();
            assertThat(session.run("""
                    MATCH (:Event {eventId:$source})-[r:CAUSES|CONTRIBUTES_TO]->(:Event {eventId:$target})
                    RETURN count(r) AS count
                    """, Map.of("source", source.toString(), "target", target.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
        }

        var revoked = pathVersion(id, 2, source, target, MediatedCausalPath.Status.REVOKED);
        consumer.mediatedPathChanged(pathMessage(revoked));
        try (var session = driver.session()) {
            assertThat(session.run(
                                    "MATCH (p:CausalPath {pathId:$id}) RETURN count(p) AS count",
                                    Map.of("id", id.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
        }
    }

    @Test
    void deadLetteredDeliveryIsNoLongerPending() {
        var message = UUID.randomUUID();
        inbox.receive(message, "RELATION", UUID.randomUUID(), 1, "c".repeat(64), NOW);
        inbox.fail(message, "TRANSIENT", true, NOW);

        inbox.deadLettered(message);

        assertThat(jdbc.sql("SELECT status || ':' || last_error_code FROM graph_projection_inbox WHERE message_id=:id")
                        .param("id", message)
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED:DEAD_LETTERED");
    }

    @Test
    void supersessionReplacesStaleEdgeAndRevocationRemovesIt() {
        var source = event();
        var target = event();
        var id = UUID.randomUUID();
        var first = relationVersion(id, 1, source, target, "CAUSES", "ACTIVE");
        consumer.relationChanged(relationMessage(first));

        var second = relationVersion(id, 2, source, target, "CONTRIBUTES_TO", "ACTIVE");
        consumer.relationChanged(relationMessage(second));
        consumer.relationChanged(relationMessage(first)); // late, out-of-order redelivery

        assertThat(edges(id)).singleElement().asString().startsWith("CONTRIBUTES_TO " + source + "->" + target + " v2");
        assertThat(count("RELATION", "ALREADY_COMPLETED"))
                .as("stale version is a no-op")
                .isEqualTo(1);

        var revoked = relationVersion(id, 3, source, target, "CONTRIBUTES_TO", "REVOKED");
        consumer.relationChanged(relationMessage(revoked));

        assertThat(edges(id)).isEmpty();
        assertThat(count("RELATION", "REMOVED")).isEqualTo(1);
        assertThat(relations.history(id))
                .extracting(EventRelationView::status)
                .containsExactly("SUPERSEDED", "SUPERSEDED", "REVOKED");
    }

    @Test
    void rebuildRestoresTheOnlineGraphFromExportsWithoutRevokedOrDeferredRelations() {
        var a = event();
        var b = event();
        var c = event();
        var kept = relationVersion(UUID.randomUUID(), 1, a, b, "CAUSES", "ACTIVE");
        consumer.relationChanged(relationMessage(kept));
        var rejectedLater = UUID.randomUUID();
        consumer.relationChanged(relationMessage(relationVersion(rejectedLater, 1, b, c, "CONTRIBUTES_TO", "ACTIVE")));
        consumer.relationChanged(relationMessage(relationVersion(rejectedLater, 2, b, c, "CONTRIBUTES_TO", "REVOKED")));
        // A deferred or rejected-without-relation hypothesis publishes no relation version at all.

        var online = dump();
        assertThat(online)
                .filteredOn(row -> row.startsWith("CAUSES") || row.startsWith("CONTRIBUTES_TO"))
                .singleElement()
                .asString()
                .startsWith("CAUSES " + a + "->" + b);

        var run = rebuild().rebuild(2);
        assertThat(health.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(finish().check().status()).isEqualTo(FinishGraphReplay.Status.READY);

        assertThat(run.events()).isEqualTo(3);
        assertThat(run.relations()).isEqualTo(1);
        assertThat(dump()).isEqualTo(online);
        var status = health.health();
        assertThat(status.getStatus()).isEqualTo(Status.UP);
        assertThat(status.getDetails())
                .containsEntry("readiness", "READY")
                .containsKeys("pending", "consumerLag")
                .extractingByKey("lastRebuild")
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("status", "COMPLETED")
                .containsEntry("events", 3)
                .containsEntry("relations", 1);
        assertThat(status.getDetails().toString())
                .doesNotContain(a.toString(), kept.relationId().toString());
    }

    @Test
    void notificationsProjectThePostgreSQLSnapshotForEveryHypothesisState() {
        var source = event();
        var target = event();
        var policy = hypothesis(source, target, "DEFERRED", "DEFER", null);
        var article = UUID.randomUUID();
        claimQuotes = Map.of(
                new HypothesisClaimQuotes.Pair(source, target),
                List.of(new GraphProjectionStore.ClaimQuote(article, "Oil fell, pushing yields lower")));
        notifyDecision(policy.hypothesisId());
        claimQuotes = Map.of();
        var terra = hypothesis(event(), event(), "DEFERRED", "DEFER", null);
        review(terra, "TERRA", "LLM_UNRESOLVED", true, List.of("TEMPORAL_INDETERMINATE"), List.of());
        var terraNotice = notifyReview(terra.hypothesisId());
        var sol = hypothesis(event(), event(), "REJECTED", "REJECT", null);
        review(sol, "SOL", "LLM_REJECT", false, List.of(), List.of());
        notifyReview(sol.hypothesisId());
        var blocked = hypothesis(event(), event(), "DEFERRED", "DEFER", null);
        review(blocked, "LUNA", "TECHNICAL_BLOCKED", false, List.of(), List.of("MISSING_GROUNDED_CONTEXT"));
        notifyReview(blocked.hypothesisId());
        consumer.modelReviewPendingSol(terraNotice);

        try (var session = driver.session()) {
            assertThat(properties(session, policy.hypothesisId()))
                    .containsEntry("status", "DEFERRED")
                    .containsEntry("decisionOutcome", "DEFER")
                    .containsEntry("reviewCount", 0L)
                    .doesNotContainKeys("modelTier", "llmOutcome", "rationale", "sourceEventId")
                    .containsEntry("claimQuotes", List.of("Oil fell, pushing yields lower"))
                    .containsEntry("claimArticleIds", List.of(article.toString()));
            assertThat(properties(session, sol.hypothesisId())).containsEntry("claimQuotes", List.of());
            assertThat(properties(session, terra.hypothesisId()))
                    .containsEntry("status", "PENDING_SOL")
                    .containsEntry("modelTier", "TERRA")
                    .containsEntry("llmOutcome", "LLM_UNRESOLVED")
                    .containsEntry("decisionOutcome", "DEFER");
            assertThat(properties(session, sol.hypothesisId()))
                    .containsEntry("status", "REJECTED")
                    .containsEntry("modelTier", "SOL")
                    .containsEntry("llmOutcome", "LLM_REJECT")
                    .containsEntry("decisionOutcome", "REJECT");
            assertThat(properties(session, blocked.hypothesisId()))
                    .containsEntry("status", "DEFERRED")
                    .containsEntry("llmOutcome", "TECHNICAL_BLOCKED")
                    .containsEntry("modelTier", "LUNA");
            assertThat(session.run("""
                    MATCH (h:CausalHypothesis) WHERE h.llmOutcome = 'LLM_UNRESOLVED'
                    RETURN count(h) AS count
                    """).single().get("count").asLong()).isOne();
            assertThat(session.run("""
                    MATCH (h:CausalHypothesis)
                    WHERE h.rationale IS NOT NULL OR h.reviewId IS NOT NULL OR h.evidenceIds IS NOT NULL
                       OR h.sourceEventId IS NOT NULL OR h.mechanismStatus IS NOT NULL
                    RETURN count(h) AS count
                    """).single().get("count").asLong()).isZero();
            assertThat(session.run("MATCH ()-[r:CAUSES|CONTRIBUTES_TO]->() RETURN count(r) AS count")
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
        }
        assertThat(count("HYPOTHESIS", "APPLIED")).isEqualTo(4);
        assertThat(count("HYPOTHESIS", "ALREADY_COMPLETED")).isEqualTo(1);
    }

    @Test
    void liveOutcomeChangesAndRebuildProduceTheSameHypothesesAndEdges() {
        var a = event();
        var b = event();
        var c = event();

        // Policy DEFER -> Terra conflict waits for Sol -> Sol accept creates an LLM edge.
        var escalated = hypothesis(a, b, "DEFERRED", "DEFER", null);
        notifyDecision(escalated.hypothesisId());
        review(escalated, "TERRA", "LLM_UNRESOLVED", true, List.of("TEMPORAL_INDETERMINATE"), List.of());
        consumer.modelReviewPendingSol(reviewNotice(escalated.hypothesisId()));
        var accepted = decided(escalated, "ACCEPTED", "ACCEPT", "LLM", "CONTRIBUTES_TO");
        review(accepted, "SOL", "LLM_ACCEPT", false, List.of("TERRA_UNRESOLVED_LUNA_SUPPORT"), List.of());
        notifyReview(accepted.hypothesisId());
        notifyDecision(accepted.hypothesisId());
        var llmEdge = UUID.randomUUID();
        consumer.relationChanged(relationMessage(relationVersion(llmEdge, 1, a, b, "CONTRIBUTES_TO", "ACTIVE")));

        // Policy ACCEPT edge -> later Terra reject revokes it.
        var policy = hypothesis(b, c, "ACCEPTED", "ACCEPT", "CONTRIBUTES_TO");
        notifyDecision(policy.hypothesisId());
        var policyEdge = UUID.randomUUID();
        consumer.relationChanged(relationMessage(relationVersion(policyEdge, 1, b, c, "CONTRIBUTES_TO", "ACTIVE")));
        var rejected = decided(policy, "REJECTED", "REJECT", "LLM", null);
        review(rejected, "TERRA", "LLM_REJECT", false, List.of("TEMPORAL_INDETERMINATE"), List.of());
        notifyReview(rejected.hypothesisId());
        notifyDecision(rejected.hypothesisId());
        consumer.relationChanged(relationMessage(relationVersion(policyEdge, 2, b, c, "CONTRIBUTES_TO", "REVOKED")));

        var live = dump();
        try (var session = driver.session()) {
            assertThat(properties(session, accepted.hypothesisId()))
                    .containsEntry("status", "ACCEPTED")
                    .containsEntry("modelTier", "SOL")
                    .containsEntry("llmOutcome", "LLM_ACCEPT");
            assertThat(properties(session, rejected.hypothesisId()))
                    .containsEntry("status", "REJECTED")
                    .containsEntry("modelTier", "TERRA")
                    .containsEntry("llmOutcome", "LLM_REJECT");
        }
        assertThat(live)
                .filteredOn(row -> row.startsWith("CAUSES") || row.startsWith("CONTRIBUTES_TO"))
                .singleElement()
                .asString()
                .startsWith("CONTRIBUTES_TO " + a + "->" + b);

        rebuildWithHypotheses().rebuild(2);
        assertThat(finish().check().status()).isEqualTo(FinishGraphReplay.Status.READY);
        assertThat(dump())
                .as("rebuild equals the live projection after outcome changes")
                .isEqualTo(live);
        rebuildWithHypotheses().rebuild(3);
        assertThat(finish().check().status()).isEqualTo(FinishGraphReplay.Status.READY);
        assertThat(dump()).as("a second rebuild changes nothing").isEqualTo(live);
    }

    /** Next decision version of a hypothesis, as validation commits it. */
    private RelationHypothesisExport.Item decided(
            RelationHypothesisExport.Item previous, String status, String outcome, String authority, String accepted) {
        var item = new RelationHypothesisExport.Item(
                previous.hypothesisId(),
                previous.candidateId(),
                previous.sourceEventId(),
                previous.targetEventId(),
                "SEARCH",
                accepted != null,
                2,
                "c".repeat(64),
                "SUPPORTED",
                UUID.randomUUID(),
                2,
                status,
                outcome,
                authority,
                List.of(),
                "CONTRIBUTES_TO",
                accepted,
                NOW.plusSeconds(3600));
        hypothesisRows.put(item.hypothesisId(), item);
        return item;
    }

    private String reviewNotice(UUID hypothesisId) {
        return mapper.writeValueAsString(
                new ModelReviewGraphMessage(UUID.randomUUID(), 1, UUID.randomUUID(), hypothesisId));
    }

    private RebuildGraphProjection rebuildWithHypotheses() {
        return new RebuildGraphProjection(
                eventExport(),
                relationExport(),
                graph,
                new ProjectGraphChanges(graph),
                rebuilds,
                NO_BACKLOG,
                () -> NOW,
                ProjectionNotificationBarrier.NO_OP,
                reviewExport,
                hypothesisExport,
                pairs -> claimQuotes);
    }

    // ---------------------------------------------------------------- upstream fixture (PostgreSQL contracts)

    private final RelationHypothesisExport hypothesisExport = new RelationHypothesisExport() {
        @Override
        public List<RelationHypothesisExport.Item> latest() {
            return List.copyOf(hypothesisRows.values());
        }
    };
    private final CausalModelReviewExport reviewExport = new CausalModelReviewExport() {
        @Override
        public List<CausalModelReviewExport.Item> latest() {
            return List.copyOf(reviewRows.values());
        }
    };

    private RelationHypothesisExport.Item hypothesis(
            UUID source, UUID target, String status, String outcome, String accepted) {
        var id = UUID.randomUUID();
        var item = new RelationHypothesisExport.Item(
                id,
                UUID.randomUUID(),
                source,
                target,
                "SEARCH",
                false,
                2,
                "c".repeat(64),
                "SUPPORTED",
                UUID.randomUUID(),
                1,
                status,
                outcome,
                "POLICY",
                List.of(),
                "CONTRIBUTES_TO",
                accepted,
                NOW);
        hypothesisRows.put(id, item);
        return item;
    }

    private void review(
            RelationHypothesisExport.Item hypothesis,
            String tier,
            String outcome,
            boolean pendingSol,
            List<String> escalation,
            List<String> hardBlocks) {
        reviewRows.put(
                hypothesis.hypothesisId(),
                new CausalModelReviewExport.Item(
                        UUID.randomUUID(),
                        hypothesis.hypothesisId(),
                        hypothesis.candidateId(),
                        hypothesis.sourceEventId(),
                        hypothesis.targetEventId(),
                        tier,
                        tier.toLowerCase() + "-model",
                        "d".repeat(64),
                        2,
                        outcome,
                        null,
                        0.6,
                        escalation,
                        List.of("MODEL_REVIEWED"),
                        hardBlocks,
                        List.of("evidence-1"),
                        "TEMPORAL_CONFIRMED",
                        "PARTIALLY_GROUNDED",
                        "COMPARABLE",
                        "stays in PostgreSQL",
                        NOW,
                        pendingSol));
    }

    private String notifyReview(UUID hypothesisId) {
        var payload = mapper.writeValueAsString(
                new ModelReviewGraphMessage(UUID.randomUUID(), 1, UUID.randomUUID(), hypothesisId));
        consumer.modelReviewCompleted(payload);
        return payload;
    }

    private void notifyDecision(UUID hypothesisId) {
        consumer.decisionCompleted(mapper.writeValueAsString(
                new CausalDecisionGraphMessage(UUID.randomUUID(), 1, UUID.randomUUID(), 1L, hypothesisId)));
    }

    private Map<String, Object> properties(Session session, UUID hypothesisId) {
        return session.run(
                        "MATCH (h:CausalHypothesis {hypothesisId:$id}) RETURN h", Map.of("id", hypothesisId.toString()))
                .single()
                .get("h")
                .asNode()
                .asMap();
    }

    private final EventGraphSnapshotReader events = new EventGraphSnapshotReader() {
        @Override
        public Optional<EventGraphSnapshot> findLatest(UUID eventId) {
            return Optional.ofNullable(eventVersions.get(eventId)).map(List::getLast);
        }

        @Override
        public Optional<EventGraphSnapshot> findVersion(UUID eventId, long version) {
            return eventVersions.getOrDefault(eventId, List.of()).stream()
                    .filter(it -> it.snapshotVersion() == version)
                    .findFirst();
        }
    };

    private final EventRelationReader relations = new EventRelationReader() {
        @Override
        public Optional<EventRelationView> find(UUID id) {
            return Optional.ofNullable(relationVersions.get(id)).map(List::getLast);
        }

        @Override
        public Optional<EventRelationView> findVersion(UUID id, long version) {
            return relationVersions.getOrDefault(id, List.of()).stream()
                    .filter(it -> it.relationVersion() == version)
                    .findFirst();
        }

        @Override
        public List<EventRelationView> history(UUID id) {
            return relationVersions.getOrDefault(id, List.of());
        }
    };

    private final MediatedCausalPathReader paths = new MediatedCausalPathReader() {
        @Override
        public Optional<MediatedCausalPath> find(UUID pathId) {
            var versions = pathVersions.get(pathId);
            return versions == null ? Optional.empty() : Optional.of(versions.getLast());
        }

        @Override
        public Optional<MediatedCausalPath> findVersion(UUID pathId, long pathVersion) {
            return pathVersions.getOrDefault(pathId, List.of()).stream()
                    .filter(path -> path.pathVersion() == pathVersion)
                    .findFirst();
        }

        @Override
        public List<MediatedCausalPath> findActiveBetween(UUID sourceEventId, UUID targetEventId) {
            return pathVersions.values().stream()
                    .map(List::getLast)
                    .filter(path -> path.status() == MediatedCausalPath.Status.ACTIVE)
                    .filter(path -> path.sourceEventId().equals(sourceEventId)
                            && path.targetEventId().equals(targetEventId))
                    .toList();
        }

        @Override
        public Optional<MediatedCausalPath> findForRelation(UUID relationId, long relationVersion) {
            return pathVersions.values().stream()
                    .map(List::getLast)
                    .filter(path -> relationId.equals(path.endToEndRelationId())
                            && Long.valueOf(relationVersion).equals(path.endToEndRelationVersion()))
                    .findFirst();
        }
    };

    private UUID event() {
        return event(UUID.randomUUID());
    }

    /** Commits an Event snapshot and delivers its change notification. */
    private UUID event(UUID eventId) {
        var snapshot = committed(eventId);
        consumer.eventChanged(mapper.writeValueAsString(new EventGraphSnapshotChanged(
                UUID.randomUUID(),
                1,
                eventId,
                1,
                1,
                1,
                snapshot.snapshotFingerprint(),
                EventGraphSnapshotChanged.ChangeKind.UPSERT,
                UUID.randomUUID(),
                UUID.randomUUID(),
                NOW)));
        return eventId;
    }

    /** Commits an Event snapshot in the fixture without delivering its notification. */
    private EventGraphSnapshot committed(UUID eventId) {
        var article = UUID.nameUUIDFromBytes(("article-" + eventId).getBytes());
        var entity = UUID.nameUUIDFromBytes(("entity-" + eventId).getBytes());
        var mention = UUID.nameUUIDFromBytes(("mention-" + eventId).getBytes());
        var snapshot = new EventGraphSnapshot(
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
                List.of(new EventGraphSnapshot.EntityNode(entity, "ORGANIZATION", "Example", 1)),
                List.of(new EventGraphSnapshot.ArticleNode(
                        article,
                        "https://example.test/" + eventId,
                        "Safe title",
                        Instant.parse("2026-01-01T01:00:00Z"),
                        "en",
                        "example")),
                List.of(new EventGraphSnapshot.SourceNode("example", "Example")),
                List.of(new EventGraphSnapshot.ReportEdge(article, eventId, List.of(mention))),
                List.of(new EventGraphSnapshot.MentionEdge(article, entity, mention, eventId, "ACTOR")),
                1,
                ProjectGraphChanges.sha256("snapshot-" + eventId));
        eventVersions.computeIfAbsent(eventId, key -> new ArrayList<>()).add(snapshot);
        return snapshot;
    }

    /** Commits a relation version; like the real reader, earlier active versions read as SUPERSEDED. */
    private EventRelationView relationVersion(
            UUID id, long version, UUID source, UUID target, String type, String status) {
        var history = relationVersions.computeIfAbsent(id, key -> new ArrayList<>());
        history.replaceAll(it -> "ACTIVE".equals(it.status()) ? copy(it, "SUPERSEDED") : it);
        var view = new EventRelationView(
                id,
                version,
                UUID.nameUUIDFromBytes(("h-" + id).getBytes()),
                source,
                target,
                type,
                status,
                UUID.nameUUIDFromBytes(("d-" + id + version).getBytes()),
                version,
                UUID.nameUUIDFromBytes(("a-" + id + version).getBytes()),
                0.81,
                EventRelationView.SCORE_KIND,
                "scoring-v1",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                null,
                null);
        history.add(view);
        return view;
    }

    private static EventRelationView copy(EventRelationView it, String status) {
        return new EventRelationView(
                it.relationId(),
                it.relationVersion(),
                it.hypothesisId(),
                it.sourceEventId(),
                it.targetEventId(),
                it.relationType(),
                status,
                it.decisionId(),
                it.decisionVersion(),
                it.analysisId(),
                it.supportScore(),
                it.scoreKind(),
                it.scoringPolicyVersion(),
                it.decisionPolicyVersion(),
                it.validFrom(),
                it.validUntil(),
                it.supersedesVersion());
    }

    /** The relation.accepted/superseded/revoked.v1 header; graph reads the detail by exact version. */
    private String relationMessage(EventRelationView view) {
        return mapper.writeValueAsString(new RelationLifecycleMessage(
                UUID.randomUUID(),
                1,
                view.relationId(),
                view.relationVersion(),
                view.status(),
                view.sourceEventId(),
                view.targetEventId(),
                view.relationType()));
    }

    private MediatedCausalPath pathVersion(
            UUID id, long version, UUID source, UUID target, MediatedCausalPath.Status status) {
        var path = MediatedCausalPath.capture(
                id,
                version,
                source,
                target,
                MediatedCausalPath.Mediation.MEDIATED,
                status,
                List.of(
                        new MediatedCausalPath.Step(
                                1,
                                MediatedCausalPath.SOURCE,
                                "CHANNEL",
                                MediatedCausalPath.Proposition.capture(
                                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", "source changed channel"),
                                List.of("evidence-1"),
                                MediatedCausalPath.Basis.CASE_EVIDENCE),
                        new MediatedCausalPath.Step(
                                2,
                                "CHANNEL",
                                MediatedCausalPath.TARGET,
                                MediatedCausalPath.Proposition.capture(
                                        "CONTRIBUTES_TO", "POSITIVE", "POSSIBLE", "channel may change target"),
                                List.of(),
                                MediatedCausalPath.Basis.HYPOTHESIZED)),
                NOW.plusSeconds(version));
        pathVersions.computeIfAbsent(id, key -> new ArrayList<>()).add(path);
        return path;
    }

    private String pathMessage(MediatedCausalPath path) {
        return mapper.writeValueAsString(new MediatedPathLifecycleMessage(
                UUID.randomUUID(),
                1,
                path.pathId(),
                path.pathVersion(),
                path.sourceEventId(),
                path.targetEventId(),
                path.mediation().name(),
                path.status().name(),
                path.materialFingerprint()));
    }

    private RebuildGraphProjection rebuild() {
        return new RebuildGraphProjection(
                eventExport(),
                relationExport(),
                graph,
                new ProjectGraphChanges(graph),
                rebuilds,
                NO_BACKLOG,
                () -> NOW);
    }

    private EventGraphSnapshotExport eventExport() {
        return new EventGraphSnapshotExport() {
            @Override
            public EventGraphExportHandle open() {
                return new EventGraphExportHandle("events", "wm-events", NOW, NOW.plusSeconds(600));
            }

            @Override
            public EventGraphSnapshotPage read(String exportId, String cursor, int size) {
                var latest = eventVersions.values().stream()
                        .map(List::getLast)
                        .sorted(Comparator.comparing(it -> it.event().eventId().toString()))
                        .toList();
                return page(
                        latest,
                        cursor,
                        size,
                        (items, next) ->
                                new EventGraphSnapshotPage(exportId, "wm-events", items, "a".repeat(64), next));
            }

            @Override
            public void close(String exportId) {}
        };
    }

    private ActiveEventRelationExport relationExport() {
        return new ActiveEventRelationExport() {
            @Override
            public ActiveEventRelationExportHandle open() {
                return new ActiveEventRelationExportHandle("relations", "wm-relations", NOW, NOW.plusSeconds(600));
            }

            @Override
            public ActiveEventRelationPage read(String exportId, String cursor, int size) {
                var active = relationVersions.values().stream()
                        .map(List::getLast)
                        .filter(it -> "ACTIVE".equals(it.status()))
                        .sorted(Comparator.comparing(it -> it.relationId().toString()))
                        .toList();
                return page(
                        active,
                        cursor,
                        size,
                        (items, next) ->
                                new ActiveEventRelationPage(exportId, "wm-relations", items, "b".repeat(64), next));
            }

            @Override
            public void close(String exportId) {}
        };
    }

    private static <T, P> P page(List<T> all, String cursor, int size, BiFunction<List<T>, String, P> page) {
        int from = cursor == null ? 0 : Integer.parseInt(cursor);
        int to = Math.min(all.size(), from + size);
        return page.apply(all.subList(from, to), to < all.size() ? Integer.toString(to) : null);
    }

    private static final ReplayProgress NO_BACKLOG = new ReplayProgress() {
        @Override
        public ReplayTarget capture() {
            return new ReplayTarget(Map.of());
        }

        @Override
        public long remaining(ReplayTarget target) {
            return 0;
        }
    };

    private FinishGraphReplay finish() {
        return new FinishGraphReplay(rebuilds, NO_BACKLOG, () -> NOW);
    }

    // ---------------------------------------------------------------- assertions

    private double count(String type, String outcome) {
        var counter = meters.find("graph_projection_messages")
                .tag("type", type)
                .tag("outcome", outcome)
                .counter();
        return counter == null ? 0 : counter.count();
    }

    private List<String> edges(UUID relationId) {
        try (var session = driver.session()) {
            return session.run("""
                    MATCH (s)-[r]->(t) WHERE r.relationId=$id
                    RETURN type(r) AS type, s.eventId AS s, t.eventId AS t, r.relationVersion AS v,
                           r.decisionId AS decision, r.supportScore AS score, r.scoreKind AS kind
                    """, Map.of("id", relationId.toString()))
                    .list(row -> row.get("type").asString() + " "
                            + row.get("s").asString() + "->" + row.get("t").asString() + " v"
                            + row.get("v").asLong()
                            + " decision=" + row.get("decision").asString() + " "
                            + row.get("score").asDouble() + " "
                            + row.get("kind").asString());
        }
    }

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
}
