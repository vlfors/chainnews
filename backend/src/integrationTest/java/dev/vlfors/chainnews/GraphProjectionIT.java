package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionInboxStore;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectionResult;
import dev.vlfors.chainnews.graph.internal.application.projection.RelationProjection;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class GraphProjectionIT {
    @Autowired
    GraphProjectionStore graph;

    @Autowired
    ProjectionInboxStore inbox;

    @Autowired
    Driver driver;

    @Autowired
    JdbcClient jdbc;

    private final UUID source = UUID.fromString("40000000-0000-0000-0000-000000000001");
    private final UUID target = UUID.fromString("40000000-0000-0000-0000-000000000002");

    @BeforeEach
    void reset() {
        graph.clearOwnedSubgraph();
        graph.ensureSchema();
    }

    @Test
    void eventUpsertIsVersionFencedAndSynchronizesScopedEdges() {
        var first = snapshot(source, 1, "a".repeat(64), true);
        assertThat(graph.projectEvent(first)).isEqualTo(ProjectionResult.APPLIED);
        assertThat(graph.projectEvent(first)).isEqualTo(ProjectionResult.DUPLICATE);
        assertThatThrownBy(() -> graph.projectEvent(snapshot(source, 1, "b".repeat(64), true)))
                .isInstanceOf(GraphProjectionContractException.class);
        assertThat(graph.projectEvent(snapshot(source, 2, "c".repeat(64), false)))
                .isEqualTo(ProjectionResult.APPLIED);
        assertThat(graph.projectEvent(first)).isEqualTo(ProjectionResult.STALE);
    }

    @Test
    void relationTypeChangeReplacesOldEdgeAndRevocationDeletesIt() {
        graph.projectEvent(snapshot(source, 1, "a".repeat(64), false));
        graph.projectEvent(snapshot(target, 1, "b".repeat(64), false));
        var relationId = UUID.randomUUID();
        var first = relation(relationId, 1, "CAUSES", "c".repeat(64));
        var replacement = relation(relationId, 2, "CONTRIBUTES_TO", "d".repeat(64));

        assertThat(graph.projectRelation(first)).isEqualTo(ProjectionResult.APPLIED);
        assertThat(graph.projectRelation(replacement)).isEqualTo(ProjectionResult.APPLIED);
        try (var session = driver.session()) {
            var row = session.run(
                            "MATCH ()-[r]->() WHERE r.relationId=$id RETURN type(r) AS type, r.scoreKind AS kind",
                            Map.of("id", relationId.toString()))
                    .single();
            assertThat(row.get("type").asString()).isEqualTo("CONTRIBUTES_TO");
            assertThat(row.get("kind").asString()).isEqualTo("POLICY_SUPPORT_SCORE");
        }
        assertThat(graph.removeRelation(relationId, 3, "e".repeat(64))).isEqualTo(ProjectionResult.REMOVED);
        try (var session = driver.session()) {
            assertThat(session.run(
                                    "MATCH ()-[r]->() WHERE r.relationId=$id RETURN count(r) AS count",
                                    Map.of("id", relationId.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
        }
        var changedEndpoints = new RelationProjection(
                relationId,
                4,
                target,
                source,
                "CAUSES",
                "ACTIVE",
                UUID.randomUUID(),
                4,
                0.8,
                "POLICY_SUPPORT_SCORE",
                "decision-v1",
                Instant.parse("2026-01-03T00:00:00Z"),
                "f".repeat(64));
        assertThatThrownBy(() -> graph.projectRelation(changedEndpoints))
                .isInstanceOf(GraphProjectionContractException.class)
                .hasMessageContaining("endpoint identity changed");
    }

    @Test
    void explicitMediationIsProjectedAsMetadataWithoutChangingTheEdgeOperator() {
        graph.projectEvent(snapshot(source, 1, "a".repeat(64), false));
        graph.projectEvent(snapshot(target, 1, "b".repeat(64), false));
        var relationId = UUID.randomUUID();
        var relation = new RelationProjection(
                relationId,
                1,
                source,
                target,
                "CONTRIBUTES_TO",
                "ACTIVE",
                UUID.randomUUID(),
                1,
                0.81,
                "POLICY_SUPPORT_SCORE",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                "c".repeat(64),
                null,
                null,
                "MEDIATED");

        assertThat(graph.projectRelation(relation)).isEqualTo(ProjectionResult.APPLIED);

        try (var session = driver.session()) {
            var row = session.run("""
                    MATCH ()-[r:CONTRIBUTES_TO]->() WHERE r.relationId=$id
                    RETURN r.mediation AS mediation, count(r) AS count
                    """, Map.of("id", relationId.toString())).single();
            assertThat(row.get("mediation").asString()).isEqualTo("MEDIATED");
            assertThat(row.get("count").asLong()).isOne();
        }
    }

    @Test
    void mediatedPathIsQueryableButNeverCreatesACompressedCausalEdgeAndRevokesIndependently() {
        graph.projectEvent(snapshot(source, 1, "a".repeat(64), false));
        graph.projectEvent(snapshot(target, 1, "b".repeat(64), false));
        var pathId = UUID.randomUUID();
        var active = path(pathId, 1, MediatedCausalPath.Status.ACTIVE);
        var projector = new ProjectGraphChanges(graph);

        assertThat(projector.path(active)).isEqualTo(ProjectionResult.APPLIED);
        assertThat(projector.path(active)).isEqualTo(ProjectionResult.DUPLICATE);

        try (var session = driver.session()) {
            var row = session.run(
                            """
                    MATCH (p:CausalPath {pathId:$id})-[:HAS_STEP]->(step:MechanismStep)
                    OPTIONAL MATCH (:Event {eventId:$source})-[r:CAUSES|CONTRIBUTES_TO]->(:Event {eventId:$target})
                    RETURN p.mediation AS mediation, count(DISTINCT step) AS steps,
                           count(DISTINCT r) AS compressed, collect(DISTINCT step.basis) AS bases
                    """,
                            Map.of("id", pathId.toString(), "source", source.toString(), "target", target.toString()))
                    .single();
            assertThat(row.get("mediation").asString()).isEqualTo("MEDIATED");
            assertThat(row.get("steps").asLong()).isEqualTo(2);
            assertThat(row.get("compressed").asLong()).isZero();
            assertThat(row.get("bases").asList(Value::asString))
                    .containsExactlyInAnyOrder("CASE_EVIDENCE", "HYPOTHESIZED");
        }

        assertThat(projector.path(path(pathId, 2, MediatedCausalPath.Status.REVOKED)))
                .isEqualTo(ProjectionResult.REMOVED);
        try (var session = driver.session()) {
            assertThat(session.run(
                                    "MATCH (p:CausalPath {pathId:$id}) RETURN count(p) AS count",
                                    Map.of("id", pathId.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
            assertThat(session.run(
                                    "MATCH (s:MechanismStep) WHERE s.stepKey STARTS WITH $prefix RETURN count(s) AS count",
                                    Map.of("prefix", pathId.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
        }
    }

    @Test
    void independentlyAcceptedMediatedPropositionCreatesExactlyOneCausalEdgeWithSeparatePathEvidence() {
        graph.projectEvent(snapshot(source, 1, "a".repeat(64), false));
        graph.projectEvent(snapshot(target, 1, "b".repeat(64), false));
        var relationId = UUID.randomUUID();
        var relation = new RelationProjection(
                relationId,
                1,
                source,
                target,
                "CONTRIBUTES_TO",
                "ACTIVE",
                UUID.randomUUID(),
                1,
                0.81,
                "POLICY_SUPPORT_SCORE",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                "c".repeat(64),
                "SUPPORTED",
                2,
                "MEDIATED");
        var path = path(UUID.randomUUID(), 1, MediatedCausalPath.Status.ACTIVE, relationId, 1L);

        assertThat(graph.projectRelation(relation)).isEqualTo(ProjectionResult.APPLIED);
        assertThat(new ProjectGraphChanges(graph).path(path)).isEqualTo(ProjectionResult.APPLIED);

        try (var session = driver.session()) {
            var row = session.run(
                            """
                    MATCH (:Event {eventId:$source})-[r:CONTRIBUTES_TO]->(:Event {eventId:$target})
                    MATCH (p:CausalPath {pathId:$path})-[:HAS_STEP]->(step:MechanismStep)
                    RETURN count(DISTINCT r) AS causalEdges, count(DISTINCT p) AS paths,
                           count(DISTINCT step) AS steps, p.endToEndRelationId AS relationId
                    """,
                            Map.of(
                                    "source",
                                    source.toString(),
                                    "target",
                                    target.toString(),
                                    "path",
                                    path.pathId().toString()))
                    .single();
            assertThat(row.get("causalEdges").asLong()).isOne();
            assertThat(row.get("paths").asLong()).isOne();
            assertThat(row.get("steps").asLong()).isEqualTo(2);
            assertThat(row.get("relationId").asString()).isEqualTo(relationId.toString());
        }
    }

    @Test
    void supportedLegsReversedLegAndCommonCauseNeverProduceAnAutomaticCompressedEdge() {
        var middle = UUID.fromString("40000000-0000-0000-0000-000000000003");
        var common = UUID.fromString("40000000-0000-0000-0000-000000000004");
        for (var id : List.of(source, middle, target, common)) {
            graph.projectEvent(snapshot(id, 1, ProjectGraphChanges.sha256(id.toString()), false));
        }

        // Supported directed path A -> B -> C.
        graph.projectRelation(relation(UUID.randomUUID(), source, middle));
        graph.projectRelation(relation(UUID.randomUUID(), middle, target));
        // Reversed first leg B -> A and a common cause D -> A/D -> C are separate propositions.
        graph.projectRelation(relation(UUID.randomUUID(), middle, source));
        graph.projectRelation(relation(UUID.randomUUID(), common, source));
        graph.projectRelation(relation(UUID.randomUUID(), common, target));

        try (var session = driver.session()) {
            var row = session.run("""
                    MATCH path=(:Event {eventId:$source})-[:CAUSES|CONTRIBUTES_TO*2..4]->(:Event {eventId:$target})
                    WITH count(path) AS traversable
                    OPTIONAL MATCH (:Event {eventId:$source})-[direct:CAUSES|CONTRIBUTES_TO]->(:Event {eventId:$target})
                    RETURN traversable, count(direct) AS compressed
                    """, Map.of("source", source.toString(), "target", target.toString()))
                    .single();
            assertThat(row.get("traversable").asLong()).isGreaterThanOrEqualTo(1);
            assertThat(row.get("compressed").asLong()).isZero();
        }
    }

    @Test
    void retireDeletesOnlyTheOwnedEventSubgraph() {
        graph.projectEvent(snapshot(source, 1, "a".repeat(64), true));

        assertThat(graph.retireEvent(source, 2, "b".repeat(64))).isEqualTo(ProjectionResult.REMOVED);
        try (var session = driver.session()) {
            assertThat(session.run(
                                    "MATCH (e:Event {eventId:$id}) RETURN count(e) AS count",
                                    Map.of("id", source.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
            assertThat(session.run("MATCH (n:Entity {projectionOwner:'chainnews'}) RETURN count(n) AS count")
                            .single()
                            .get("count")
                            .asLong())
                    .isOne();
            assertThat(session.run(
                                    "MATCH ()-[r:MENTIONS]->() WHERE r.eventId=$id RETURN count(r) AS count",
                                    Map.of("id", source.toString()))
                            .single()
                            .get("count")
                            .asLong())
                    .isZero();
        }
    }

    private MediatedCausalPath path(UUID pathId, long version, MediatedCausalPath.Status status) {
        return path(pathId, version, status, null, null);
    }

    private MediatedCausalPath path(
            UUID pathId, long version, MediatedCausalPath.Status status, UUID relationId, Long relationVersion) {
        var first = new MediatedCausalPath.Step(
                1,
                MediatedCausalPath.SOURCE,
                "CHANNEL",
                MediatedCausalPath.Proposition.capture(
                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", "Source changed the channel"),
                List.of("evidence-a"),
                MediatedCausalPath.Basis.CASE_EVIDENCE);
        var second = new MediatedCausalPath.Step(
                2,
                "CHANNEL",
                MediatedCausalPath.TARGET,
                MediatedCausalPath.Proposition.capture(
                        "CONTRIBUTES_TO", "POSITIVE", "POSSIBLE", "Channel may contribute to target"),
                List.of(),
                MediatedCausalPath.Basis.HYPOTHESIZED);
        return MediatedCausalPath.capture(
                pathId,
                version,
                source,
                target,
                MediatedCausalPath.Mediation.MEDIATED,
                status,
                relationId,
                relationVersion,
                List.of(first, second),
                Instant.parse("2026-01-03T00:00:00Z").plusSeconds(version));
    }

    @Test
    void inboxDeduplicatesAndRejectsEqualVersionConflict() {
        var id = UUID.randomUUID();
        var message = UUID.randomUUID();
        var now = Instant.now();
        assertThat(inbox.receive(message, "EVENT", id, 1, "1".repeat(64), now))
                .isEqualTo(ProjectionInboxStore.Receipt.NEW);
        inbox.complete(message, "APPLIED", now);
        assertThat(inbox.receive(message, "EVENT", id, 1, "1".repeat(64), now))
                .isEqualTo(ProjectionInboxStore.Receipt.COMPLETED);
        var conflicting = UUID.randomUUID();
        assertThat(inbox.receive(conflicting, "EVENT", id, 1, "2".repeat(64), now))
                .as("the conflict is recorded, not rolled back")
                .isEqualTo(ProjectionInboxStore.Receipt.REJECTED);
        assertThat(jdbc.sql("SELECT status || ':' || last_error_code FROM graph_projection_inbox WHERE message_id=:id")
                        .param("id", conflicting)
                        .query(String.class)
                        .single())
                .isEqualTo("FAILED:VERSION_CONFLICT");
    }

    private EventGraphSnapshot snapshot(UUID id, long version, String fingerprint, boolean membership) {
        var article = UUID.nameUUIDFromBytes(("article-" + id).getBytes());
        var entity = UUID.nameUUIDFromBytes(("entity-" + id).getBytes());
        return new EventGraphSnapshot(
                new EventGraphSnapshot.EventNode(
                        id,
                        "MARKET_MOVEMENT",
                        "OCCURRED",
                        Instant.parse("2026-01-01T00:00:00Z"),
                        null,
                        "DAY",
                        null,
                        null,
                        version,
                        version),
                membership
                        ? List.of(new EventGraphSnapshot.EntityNode(entity, "ORGANIZATION", "Example", 1))
                        : List.of(),
                membership
                        ? List.of(new EventGraphSnapshot.ArticleNode(
                                article,
                                "https://example.test/" + id,
                                "Safe title",
                                Instant.parse("2026-01-01T01:00:00Z"),
                                "en",
                                "example"))
                        : List.of(),
                membership ? List.of(new EventGraphSnapshot.SourceNode("example", "Example")) : List.of(),
                membership
                        ? List.of(new EventGraphSnapshot.ReportEdge(article, id, List.of(UUID.randomUUID())))
                        : List.of(),
                membership
                        ? List.of(new EventGraphSnapshot.MentionEdge(article, entity, UUID.randomUUID(), id, "ACTOR"))
                        : List.of(),
                version,
                fingerprint);
    }

    private RelationProjection relation(UUID id, long version, String type, String fingerprint) {
        return new RelationProjection(
                id,
                version,
                source,
                target,
                type,
                "ACTIVE",
                UUID.randomUUID(),
                version,
                0.81,
                "POLICY_SUPPORT_SCORE",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                fingerprint);
    }

    private RelationProjection relation(UUID id, UUID from, UUID to) {
        return new RelationProjection(
                id,
                1,
                from,
                to,
                "CONTRIBUTES_TO",
                "ACTIVE",
                UUID.randomUUID(),
                1,
                0.81,
                "POLICY_SUPPORT_SCORE",
                "decision-v1",
                Instant.parse("2026-01-02T00:00:00Z"),
                ProjectGraphChanges.sha256(id.toString()));
    }
}
