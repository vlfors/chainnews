package dev.vlfors.chainnews.graph.internal.adapter.neo4j;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore.HypothesisProjection;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphEndpointMissingException;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectionFingerprint;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectionResult;
import dev.vlfors.chainnews.graph.internal.application.projection.RelationProjection;
import dev.vlfors.chainnews.graph.internal.application.projection.MediatedPathProjection;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Result;
import org.neo4j.driver.TransactionContext;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Optional;

/** Neo4j mutation adapter. Every mutation is atomic and independently replay-safe. */
@Repository
public class Neo4jGraphProjectionStore implements GraphProjectionStore {
    private static final String OWNER = "chainnews";
    private final Driver driver;
    private final AtomicBoolean schemaReady = new AtomicBoolean();

    public Neo4jGraphProjectionStore(Driver driver) {
        this.driver = driver;
    }

    @Override
    public void ensureSchema() {
        if (schemaReady.get()) return;
        try (var session = driver.session()) {
            session.run("CREATE CONSTRAINT chainnews_event_id IF NOT EXISTS FOR (n:Event) REQUIRE n.eventId IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_entity_id IF NOT EXISTS FOR (n:Entity) REQUIRE n.entityId IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_article_id IF NOT EXISTS FOR (n:Article) REQUIRE n.articleId IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_source_key IF NOT EXISTS FOR (n:Source) REQUIRE n.sourceKey IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_relation_identity IF NOT EXISTS FOR (n:RelationIdentity) REQUIRE n.relationId IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_hypothesis_id IF NOT EXISTS FOR (n:CausalHypothesis) REQUIRE n.hypothesisId IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_causal_path_id IF NOT EXISTS FOR (n:CausalPath) REQUIRE n.pathId IS UNIQUE")
                    .consume();
            session.run(
                            "CREATE CONSTRAINT chainnews_mechanism_step_key IF NOT EXISTS FOR (n:MechanismStep) REQUIRE n.stepKey IS UNIQUE")
                    .consume();
            session.run("CREATE INDEX chainnews_event_type IF NOT EXISTS FOR (n:Event) ON (n.canonicalType)")
                    .consume();
            session.run("CREATE INDEX chainnews_event_lifecycle IF NOT EXISTS FOR (n:Event) ON (n.lifecycleStatus)")
                    .consume();
            session.run("CREATE INDEX chainnews_event_started IF NOT EXISTS FOR (n:Event) ON (n.startedAt)")
                    .consume();
            session.run("CREATE INDEX chainnews_article_published IF NOT EXISTS FOR (n:Article) ON (n.publishedAt)")
                    .consume();
            schemaReady.set(true);
        }
    }

    @Override
    public ProjectionResult projectEvent(EventGraphSnapshot snapshot) {
        ensureSchema();
        try (var session = driver.session()) {
            return session.executeWrite(tx -> projectEvent(tx, snapshot));
        }
    }

    private ProjectionResult projectEvent(TransactionContext tx, EventGraphSnapshot snapshot) {
        var existing = singleOrNull(tx.run(
                "MATCH (e:Event {eventId:$id}) RETURN e.snapshotVersion AS version, "
                        + "e.snapshotFingerprint AS fingerprint, e.projectionOwner AS owner",
                Map.of("id", snapshot.event().eventId().toString())));
        if (existing != null) {
            if (!OWNER.equals(existing.get("owner").asString())) {
                throw new GraphProjectionContractException("Event business key belongs to another projection owner");
            }
            var version = existing.get("version").asLong();
            if (version > snapshot.snapshotVersion()) return ProjectionResult.STALE;
            if (version == snapshot.snapshotVersion()) {
                if (existing.get("fingerprint").asString().equals(snapshot.snapshotFingerprint())) {
                    return ProjectionResult.DUPLICATE;
                }
                throw new GraphProjectionContractException("equal Event version has a different fingerprint");
            }
        }
        var event = snapshot.event();
        var params = new HashMap<String, Object>();
        params.put("id", event.eventId().toString());
        params.put("type", event.canonicalType());
        params.put("lifecycle", event.lifecycleStatus());
        params.put("started", neo4jTime(event.startedAt()));
        params.put("ended", neo4jTime(event.endedAt()));
        params.put("granularity", event.timeGranularity());
        params.put("title", event.canonicalTitle());
        params.put("description", event.canonicalDescription());
        params.put("facts", event.eventFactsVersion());
        params.put("membership", event.membershipVersion());
        params.put("version", snapshot.snapshotVersion());
        params.put("fingerprint", snapshot.snapshotFingerprint());
        params.put("projectedAt", neo4jTime(Instant.now()));
        params.put("owner", OWNER);
        tx.run("""
                MERGE (e:Event {eventId:$id})
                SET e.canonicalType=$type, e.lifecycleStatus=$lifecycle, e.startedAt=$started, e.endedAt=$ended,
                    e.timeGranularity=$granularity, e.canonicalTitle=$title, e.canonicalDescription=$description,
                    e.eventFactsVersion=$facts, e.membershipVersion=$membership, e.snapshotVersion=$version,
                    e.snapshotFingerprint=$fingerprint, e.projectedAt=$projectedAt, e.projectionOwner=$owner
                """, params).consume();
        tx.run(
                        "MATCH (e:Event {eventId:$id})-[r:INVOLVES]->() DELETE r",
                        Map.of("id", event.eventId().toString()))
                .consume();
        // Scoped MENTIONS hang off Articles that REPORT this Event; delete them before the REPORTS anchor.
        tx.run("""
                MATCH (:Event {eventId:$id})<-[:REPORTS]-(:Article)-[r:MENTIONS]->() WHERE r.eventId=$id DELETE r
                """, Map.of("id", event.eventId().toString())).consume();
        tx.run(
                        "MATCH ()-[r:REPORTS]->(e:Event {eventId:$id}) DELETE r",
                        Map.of("id", event.eventId().toString()))
                .consume();

        snapshot.sources().forEach(source -> {
            assertOwnedOrAbsent(tx, "Source", "sourceKey", source.sourceKey());
            tx.run(
                            """
                MERGE (s:Source {sourceKey:$key})
                ON CREATE SET s.projectionOwner=$owner
                SET s.displayName=$name, s.projectedAt=$at
                """,
                            Map.of(
                                    "key",
                                    source.sourceKey(),
                                    "owner",
                                    OWNER,
                                    "name",
                                    source.displayName(),
                                    "at",
                                    neo4jTime(Instant.now())))
                    .consume();
        });
        snapshot.articles().forEach(article -> {
            assertOwnedOrAbsent(tx, "Article", "articleId", article.articleId().toString());
            var values = new HashMap<String, Object>();
            values.put("id", article.articleId().toString());
            values.put("url", article.canonicalUrl());
            values.put("title", article.title());
            values.put("published", neo4jTime(article.publishedAt()));
            values.put("language", article.language());
            values.put("source", article.sourceKey());
            values.put("owner", OWNER);
            values.put("at", neo4jTime(Instant.now()));
            tx.run("""
                    MATCH (s:Source {sourceKey:$source})
                    MERGE (a:Article {articleId:$id}) ON CREATE SET a.projectionOwner=$owner
                    SET a.canonicalUrl=$url, a.title=$title, a.publishedAt=$published, a.language=$language, a.projectedAt=$at
                    MERGE (s)-[:PUBLISHED]->(a)
                    """, values).consume();
        });
        snapshot.entities().forEach(entity -> {
            assertOwnedOrAbsent(tx, "Entity", "entityId", entity.entityId().toString());
            tx.run(
                            """
                MERGE (n:Entity {entityId:$id}) ON CREATE SET n.projectionOwner=$owner
                SET n.entityType=$type, n.displayName=$name, n.sourceVersion=$version, n.projectedAt=$at
                """,
                            Map.of(
                                    "id",
                                    entity.entityId().toString(),
                                    "owner",
                                    OWNER,
                                    "type",
                                    entity.entityType(),
                                    "name",
                                    entity.displayName(),
                                    "version",
                                    entity.sourceVersion(),
                                    "at",
                                    neo4jTime(Instant.now())))
                    .consume();
        });
        snapshot.reports()
                .forEach(report -> tx.run(
                                """
                MATCH (a:Article {articleId:$article}), (e:Event {eventId:$event})
                CREATE (a)-[:REPORTS {snapshotVersion:$version, membershipVersion:$membership,
                    mentionCount:$count, mentionIds:$mentions, projectedAt:$at}]->(e)
                """,
                                Map.of(
                                        "article",
                                        report.articleId().toString(),
                                        "event",
                                        report.eventId().toString(),
                                        "version",
                                        snapshot.snapshotVersion(),
                                        "membership",
                                        event.membershipVersion(),
                                        "count",
                                        report.mentionIds().size(),
                                        "mentions",
                                        report.mentionIds().stream()
                                                .map(UUID::toString)
                                                .toList(),
                                        "at",
                                        neo4jTime(Instant.now())))
                        .consume());
        snapshot.mentions().forEach(mention -> {
            tx.run(
                            """
                    MATCH (a:Article {articleId:$article}), (n:Entity {entityId:$entity})
                    CREATE (a)-[:MENTIONS {mentionId:$mention, eventId:$event, role:$role, projectedAt:$at}]->(n)
                    """,
                            Map.of(
                                    "article",
                                    mention.articleId().toString(),
                                    "entity",
                                    mention.entityId().toString(),
                                    "mention",
                                    mention.mentionId().toString(),
                                    "event",
                                    mention.eventId().toString(),
                                    "role",
                                    mention.role(),
                                    "at",
                                    neo4jTime(Instant.now())))
                    .consume();
        });
        snapshot.involves()
                .forEach(involves -> tx.run(
                                """
                MATCH (e:Event {eventId:$event}), (n:Entity {entityId:$entity})
                MERGE (e)-[r:INVOLVES {role:$role}]->(n)
                SET r.eventFactsVersion=$version, r.projectedAt=$at
                """,
                                Map.of(
                                        "event",
                                        involves.eventId().toString(),
                                        "entity",
                                        involves.entityId().toString(),
                                        "role",
                                        involves.role(),
                                        "version",
                                        event.eventFactsVersion(),
                                        "at",
                                        neo4jTime(Instant.now())))
                        .consume());
        return ProjectionResult.APPLIED;
    }

    @Override
    public ProjectionResult retireEvent(UUID eventId, long snapshotVersion, String fingerprint) {
        ensureSchema();
        try (var session = driver.session()) {
            return session.executeWrite(tx -> {
                var existing = singleOrNull(tx.run("""
                        MATCH (e:Event {eventId:$id})
                        RETURN e.snapshotVersion AS version, e.projectionOwner AS owner
                        """, Map.of("id", eventId.toString())));
                if (existing == null) return ProjectionResult.DUPLICATE;
                if (!OWNER.equals(existing.get("owner").asString())) {
                    throw new GraphProjectionContractException(
                            "Event business key belongs to another projection owner");
                }
                if (existing.get("version").asLong() > snapshotVersion) return ProjectionResult.STALE;
                tx.run("MATCH ()-[r:MENTIONS]->() WHERE r.eventId=$id DELETE r", Map.of("id", eventId.toString()))
                        .consume();
                tx.run(
                                "MATCH (e:Event {eventId:$id, projectionOwner:$owner}) DETACH DELETE e",
                                Map.of("id", eventId.toString(), "owner", OWNER))
                        .consume();
                return ProjectionResult.REMOVED;
            });
        }
    }

    @Override
    public ProjectionResult projectRelation(RelationProjection relation) {
        ensureSchema();
        try (var session = driver.session()) {
            return session.executeWrite(tx -> projectRelation(tx, relation));
        }
    }

    @Override
    public ProjectionResult projectHypothesis(HypothesisProjection hypothesis) {
        ensureSchema();
        try (var session = driver.session()) {
            return session.executeWrite(tx -> {
                var values = new HashMap<String, Object>();
                values.put("id", hypothesis.hypothesisId().toString());
                values.put(
                        "review",
                        hypothesis.lastReviewId() == null
                                ? null
                                : hypothesis.lastReviewId().toString());
                values.put(
                        "candidate",
                        hypothesis.candidateId() == null
                                ? null
                                : hypothesis.candidateId().toString());
                values.put("source", hypothesis.sourceEventId().toString());
                values.put("target", hypothesis.targetEventId().toString());
                values.put("origin", hypothesis.origin());
                values.put("active", hypothesis.active());
                values.put("hypothesisVersion", hypothesis.hypothesisVersion());
                values.put("inputFingerprint", hypothesis.inputFingerprint());
                values.put("analysisConclusion", hypothesis.analysisConclusion());
                values.put("status", hypothesis.status());
                values.put("llmOutcome", hypothesis.llmOutcome());
                values.put("decisionOutcome", hypothesis.decisionOutcome());
                values.put("recommendedType", hypothesis.recommendedType());
                values.put("acceptedType", hypothesis.acceptedType());
                values.put("tier", hypothesis.tier());
                values.put("model", hypothesis.model());
                values.put("confidence", hypothesis.confidence());
                values.put("reviewCount", hypothesis.reviewCount());
                values.put("escalation", hypothesis.escalationReasonCodes());
                values.put("decision", hypothesis.decisionReasonCodes());
                values.put("hardBlocks", hypothesis.hardBlockCodes());
                values.put("reviewed", neo4jTime(hypothesis.reviewedAt()));
                values.put(
                        "claimQuotes",
                        hypothesis.claimQuotes().stream()
                                .map(GraphProjectionStore.ClaimQuote::quote)
                                .toList());
                values.put(
                        "claimArticleIds",
                        hypothesis.claimQuotes().stream()
                                .map(quote -> quote.articleId().toString())
                                .toList());
                values.put("owner", OWNER);
                var written = singleOrNull(tx.run("""
                        MERGE (h:CausalHypothesis {hypothesisId:$id}) ON CREATE SET h.projectionOwner=$owner
                        WITH h WHERE h.hypothesisVersion IS NULL OR h.hypothesisVersion < $hypothesisVersion
                            OR (h.hypothesisVersion = $hypothesisVersion AND (
                                ($reviewed IS NOT NULL AND (h.lastReviewedAt IS NULL OR h.lastReviewedAt <= $reviewed))
                                OR ($reviewed IS NULL AND h.lastReviewedAt IS NULL)))
                        SET h.candidateId=$candidate, h.origin=$origin, h.active=$active,
                            h.hypothesisVersion=$hypothesisVersion, h.inputFingerprint=$inputFingerprint,
                            h.analysisConclusion=$analysisConclusion, h.status=$status, h.llmOutcome=$llmOutcome,
                            h.decisionOutcome=$decisionOutcome, h.recommendedType=$recommendedType,
                            h.acceptedType=$acceptedType, h.modelTier=$tier, h.model=$model, h.confidence=$confidence,
                            h.reviewCount=$reviewCount, h.escalationReasonCodes=$escalation,
                            h.decisionReasonCodes=$decision, h.hardBlockCodes=$hardBlocks,
                            h.lastReviewId=$review, h.lastReviewedAt=$reviewed,
                            h.claimQuotes=$claimQuotes, h.claimArticleIds=$claimArticleIds
                        REMOVE h.reviewId, h.reviewedAt, h.relationType, h.rationale, h.sourceEventId, h.targetEventId,
                            h.evidenceIds, h.temporalBasis, h.mechanismStatus, h.alternativeCauseAssessment
                        RETURN h.hypothesisId AS id
                        """, values));
                if (written == null) return ProjectionResult.STALE;
                var endpoints = singleOrNull(tx.run("""
                        MATCH (s:Event {eventId:$source}), (h:CausalHypothesis {hypothesisId:$id}), (t:Event {eventId:$target})
                        MERGE (s)-[:SOURCE_OF {projectionOwner:$owner}]->(h)
                        MERGE (h)-[:TARGETS {projectionOwner:$owner}]->(t)
                        RETURN h.hypothesisId AS id
                        """, values));
                if (endpoints == null) throw new GraphEndpointMissingException("hypothesis Event endpoint is missing");
                return ProjectionResult.APPLIED;
            });
        }
    }

    private ProjectionResult projectRelation(TransactionContext tx, RelationProjection relation) {
        var identity =
                singleOrNull(tx.run("""
                MATCH (i:RelationIdentity {relationId:$id})
                RETURN i.sourceEventId AS source, i.targetEventId AS target, i.metadataOwner AS owner
                """, Map.of("id", relation.relationId().toString())));
        if (identity != null
                && (!OWNER.equals(identity.get("owner").asString())
                        || !identity.get("source")
                                .asString()
                                .equals(relation.sourceEventId().toString())
                        || !identity.get("target")
                                .asString()
                                .equals(relation.targetEventId().toString()))) {
            throw new GraphProjectionContractException("relation endpoint identity changed");
        }
        tx.run(
                        """
                MERGE (i:RelationIdentity {relationId:$id})
                ON CREATE SET i.sourceEventId=$source, i.targetEventId=$target, i.metadataOwner=$owner
                """,
                        Map.of(
                                "id",
                                relation.relationId().toString(),
                                "source",
                                relation.sourceEventId().toString(),
                                "target",
                                relation.targetEventId().toString(),
                                "owner",
                                OWNER))
                .consume();
        var existing = singleOrNull(tx.run(
                EDGE_BY_ENDPOINTS + """
                RETURN r.relationVersion AS version, r.projectionFingerprint AS fingerprint,
                       s.eventId AS source, t.eventId AS target
                """,
                endpoints(
                        relation.relationId(),
                        relation.sourceEventId().toString(),
                        relation.targetEventId().toString())));
        if (existing != null) {
            if (!existing.get("source")
                            .asString()
                            .equals(relation.sourceEventId().toString())
                    || !existing.get("target")
                            .asString()
                            .equals(relation.targetEventId().toString())) {
                throw new GraphProjectionContractException("relation endpoint identity changed");
            }
            var version = existing.get("version").asLong();
            if (version > relation.relationVersion()) return ProjectionResult.STALE;
            if (version == relation.relationVersion()) {
                if (existing.get("fingerprint").asString().equals(relation.fingerprint()))
                    return ProjectionResult.DUPLICATE;
                throw new GraphProjectionContractException("equal relation version has a different fingerprint");
            }
            tx.run(
                            EDGE_BY_ENDPOINTS + " DELETE r",
                            endpoints(
                                    relation.relationId(),
                                    relation.sourceEventId().toString(),
                                    relation.targetEventId().toString()))
                    .consume();
        }
        var query = switch (relation.relationType()) {
            case "CAUSES" -> relationCreate("CAUSES");
            case "CONTRIBUTES_TO" -> relationCreate("CONTRIBUTES_TO");
            default ->
                throw new GraphProjectionContractException("unsupported relation type: " + relation.relationType());
        };
        var values = new HashMap<String, Object>();
        values.put("source", relation.sourceEventId().toString());
        values.put("target", relation.targetEventId().toString());
        values.put("id", relation.relationId().toString());
        values.put("version", relation.relationVersion());
        values.put("decision", relation.decisionId().toString());
        values.put("decisionVersion", relation.decisionVersion());
        values.put("policy", relation.decisionPolicyVersion());
        values.put("score", relation.supportScore());
        values.put("scoreKind", relation.scoreKind());
        values.put("validFrom", neo4jTime(relation.validFrom()));
        values.put("fingerprint", relation.fingerprint());
        values.put("at", neo4jTime(Instant.now()));
        values.put("evidenceLevel", relation.evidenceLevel());
        values.put("finalVerdictVersion", relation.finalVerdictVersion());
        values.put("mediation", relation.mediation());
        var summary = tx.run(query, values).consume();
        if (summary.counters().relationshipsCreated() != 1) {
            throw new GraphEndpointMissingException("relation Event endpoint is missing");
        }
        return ProjectionResult.APPLIED;
    }

    /** Causal edge of one relation, found through the indexed Event endpoints instead of an edge scan. */
    private static final String EDGE_BY_ENDPOINTS = """
            MATCH (s:Event {eventId:$source})-[r:CAUSES|CONTRIBUTES_TO]->(t:Event {eventId:$target})
            WHERE r.relationId=$id
            """;

    private static Map<String, Object> endpoints(UUID relationId, String source, String target) {
        return Map.of("id", relationId.toString(), "source", source, "target", target);
    }

    private static String relationCreate(String type) {
        return "MATCH (s:Event {eventId:$source}), (t:Event {eventId:$target}) " + "CREATE (s)-[r:"
                + type + "]->(t) SET r.relationId=$id, r.relationVersion=$version, "
                + "r.decisionId=$decision, r.decisionVersion=$decisionVersion, r.decisionPolicyVersion=$policy, "
                + "r.supportScore=$score, r.scoreKind=$scoreKind, r.validFrom=$validFrom, "
                + "r.projectionFingerprint=$fingerprint, r.projectedAt=$at, "
                + "r.evidenceLevel=$evidenceLevel, r.finalVerdictVersion=$finalVerdictVersion, "
                + "r.mediation=$mediation";
    }

    @Override
    public ProjectionResult removeRelation(UUID relationId, long relationVersion, String fingerprint) {
        try (var session = driver.session()) {
            return session.executeWrite(tx -> {
                var identity = singleOrNull(tx.run("""
                        MATCH (i:RelationIdentity {relationId:$id})
                        RETURN i.sourceEventId AS source, i.targetEventId AS target
                        """, Map.of("id", relationId.toString())));
                // Every edge is created together with its identity; graphs projected before identities
                // existed fall back to a scan until the next rebuild.
                var match = identity == null
                        ? "MATCH ()-[r:CAUSES|CONTRIBUTES_TO]->() WHERE r.relationId=$id"
                        : EDGE_BY_ENDPOINTS;
                var params = identity == null
                        ? Map.<String, Object>of("id", relationId.toString())
                        : endpoints(
                                relationId,
                                identity.get("source").asString(),
                                identity.get("target").asString());
                var row = singleOrNull(tx.run(match + " RETURN r.relationVersion AS version", params));
                if (row == null) return ProjectionResult.DUPLICATE;
                if (row.get("version").asLong() > relationVersion) return ProjectionResult.STALE;
                tx.run(match + " DELETE r", params).consume();
                // Keep endpoint identity as projection metadata so a later version cannot reuse
                // the same relationId with another source/target after revocation.
                return ProjectionResult.REMOVED;
            });
        }
    }

    @Override
    public ProjectionResult projectPath(MediatedPathProjection path) {
        ensureSchema();
        try (var session = driver.session()) {
            return session.executeWrite(tx -> {
                var existing =
                        singleOrNull(tx.run("""
                        MATCH (p:CausalPath {pathId:$id})
                        RETURN p.pathVersion AS version, p.materialFingerprint AS fingerprint,
                               p.sourceEventId AS source, p.targetEventId AS target
                        """, Map.of("id", path.pathId().toString())));
                if (existing != null) {
                    if (!existing.get("source")
                                    .asString()
                                    .equals(path.sourceEventId().toString())
                            || !existing.get("target")
                                    .asString()
                                    .equals(path.targetEventId().toString())) {
                        throw new GraphProjectionContractException("mediated path endpoint identity changed");
                    }
                    var version = existing.get("version").asLong();
                    if (version > path.pathVersion()) return ProjectionResult.STALE;
                    if (version == path.pathVersion()) {
                        if (existing.get("fingerprint").asString().equals(path.fingerprint())) {
                            return ProjectionResult.DUPLICATE;
                        }
                        throw new GraphProjectionContractException("equal path version has a different fingerprint");
                    }
                    deletePath(tx, path.pathId());
                }
                var endpoints = singleOrNull(tx.run(
                        """
                        MATCH (s:Event {eventId:$source}), (t:Event {eventId:$target})
                        RETURN s.eventId AS source, t.eventId AS target
                        """,
                        Map.of(
                                "source",
                                path.sourceEventId().toString(),
                                "target",
                                path.targetEventId().toString())));
                if (endpoints == null)
                    throw new GraphEndpointMissingException("mediated path Event endpoint is missing");
                var values = new HashMap<String, Object>();
                values.put("id", path.pathId().toString());
                values.put("version", path.pathVersion());
                values.put("source", path.sourceEventId().toString());
                values.put("target", path.targetEventId().toString());
                values.put("mediation", path.mediation());
                values.put("fingerprint", path.fingerprint());
                values.put(
                        "relation",
                        path.endToEndRelationId() == null
                                ? null
                                : path.endToEndRelationId().toString());
                values.put("relationVersion", path.endToEndRelationVersion());
                values.put("recordedAt", neo4jTime(path.recordedAt()));
                values.put("projectedAt", neo4jTime(Instant.now()));
                values.put("owner", OWNER);
                tx.run("""
                        MATCH (s:Event {eventId:$source}), (t:Event {eventId:$target})
                        CREATE (p:CausalPath {pathId:$id, pathVersion:$version, sourceEventId:$source,
                            targetEventId:$target, mediation:$mediation, materialFingerprint:$fingerprint,
                            endToEndRelationId:$relation, endToEndRelationVersion:$relationVersion,
                            recordedAt:$recordedAt, projectedAt:$projectedAt, projectionOwner:$owner})
                        CREATE (s)-[:PATH_SOURCE {projectionOwner:$owner}]->(p)
                        CREATE (p)-[:PATH_TARGET {projectionOwner:$owner}]->(t)
                        """, values).consume();
                for (var step : path.steps()) {
                    var stepValues = new HashMap<String, Object>();
                    stepValues.put("path", path.pathId().toString());
                    stepValues.put("key", path.pathId() + ":" + step.position());
                    stepValues.put("position", step.position());
                    stepValues.put("cause", step.causeRef());
                    stepValues.put("effect", step.effectRef());
                    stepValues.put("operator", step.operator());
                    stepValues.put("polarity", step.polarity());
                    stepValues.put("modality", step.modality());
                    stepValues.put("content", step.content());
                    stepValues.put("proposition", step.propositionFingerprint());
                    stepValues.put("evidence", step.evidenceIds());
                    stepValues.put("basis", step.basis());
                    stepValues.put("owner", OWNER);
                    tx.run("""
                            MATCH (p:CausalPath {pathId:$path})
                            CREATE (step:MechanismStep {stepKey:$key, position:$position, causeRef:$cause,
                                effectRef:$effect, operator:$operator, polarity:$polarity, modality:$modality,
                                content:$content, propositionFingerprint:$proposition, evidenceIds:$evidence,
                                basis:$basis, projectionOwner:$owner})
                            CREATE (p)-[:HAS_STEP {position:$position, projectionOwner:$owner}]->(step)
                            """, stepValues).consume();
                }
                for (int position = 1; position < path.steps().size(); position++) {
                    tx.run(
                                    """
                            MATCH (a:MechanismStep {stepKey:$first}), (b:MechanismStep {stepKey:$second})
                            CREATE (a)-[:NEXT {projectionOwner:$owner}]->(b)
                            """,
                                    Map.of(
                                            "first",
                                            path.pathId() + ":" + position,
                                            "second",
                                            path.pathId() + ":" + (position + 1),
                                            "owner",
                                            OWNER))
                            .consume();
                }
                return ProjectionResult.APPLIED;
            });
        }
    }

    @Override
    public ProjectionResult removePath(UUID pathId, long pathVersion, String fingerprint) {
        try (var session = driver.session()) {
            return session.executeWrite(tx -> {
                var existing = singleOrNull(tx.run("""
                        MATCH (p:CausalPath {pathId:$id})
                        RETURN p.pathVersion AS version
                        """, Map.of("id", pathId.toString())));
                if (existing == null) return ProjectionResult.DUPLICATE;
                if (existing.get("version").asLong() > pathVersion) return ProjectionResult.STALE;
                deletePath(tx, pathId);
                return ProjectionResult.REMOVED;
            });
        }
    }

    private static void deletePath(TransactionContext tx, UUID pathId) {
        tx.run("""
                MATCH (p:CausalPath {pathId:$id})-[:HAS_STEP]->(step:MechanismStep)
                DETACH DELETE step
                """, Map.of("id", pathId.toString())).consume();
        tx.run("MATCH (p:CausalPath {pathId:$id}) DETACH DELETE p", Map.of("id", pathId.toString()))
                .consume();
    }

    @Override
    public void clearOwnedSubgraph() {
        // Auto-commit batches keep large graphs out of a single transaction; only owner-marked nodes are touched.
        try (var session = driver.session()) {
            session.run("""
                    MATCH (n {projectionOwner:$owner})
                    CALL (n) { DETACH DELETE n } IN TRANSACTIONS OF 1000 ROWS
                    """, Map.of("owner", OWNER)).consume();
            session.run("MATCH (i:RelationIdentity {metadataOwner:$owner}) DELETE i", Map.of("owner", OWNER))
                    .consume();
        }
    }

    @Override
    public OwnedCounts countOwned() {
        try (var session = driver.session()) {
            var events = session.run(
                            "MATCH (e:Event {projectionOwner:$owner}) RETURN count(e) AS count", Map.of("owner", OWNER))
                    .single()
                    .get("count")
                    .asLong();
            var relations = session.run("""
                    MATCH (:Event {projectionOwner:$owner})-[r:CAUSES|CONTRIBUTES_TO]->(:Event {projectionOwner:$owner})
                    RETURN count(r) AS count
                    """, Map.of("owner", OWNER))
                    .single()
                    .get("count")
                    .asLong();
            var nodes = session.run(
                            "MATCH (n {projectionOwner:$owner}) RETURN count(n) AS count", Map.of("owner", OWNER))
                    .single()
                    .get("count")
                    .asLong();
            var hypotheses = session.run(
                            "MATCH (h:CausalHypothesis {projectionOwner:$owner}) RETURN count(h) AS count",
                            Map.of("owner", OWNER))
                    .single()
                    .get("count")
                    .asLong();
            var edges = session.run("""
                    MATCH (s {projectionOwner:$owner})-[r]->(t {projectionOwner:$owner}) RETURN count(r) AS count
                    """, Map.of("owner", OWNER))
                    .single()
                    .get("count")
                    .asLong();
            return new OwnedCounts(events, relations, nodes, edges, hypotheses);
        }
    }

    @Override
    public long countMediatedPaths() {
        try (var session = driver.session()) {
            return session.run(
                            "MATCH (p:CausalPath {projectionOwner:$owner}) RETURN count(p) AS count",
                            Map.of("owner", OWNER))
                    .single()
                    .get("count")
                    .asLong();
        }
    }

    @Override
    public Optional<String> fingerprintMediatedPaths() {
        try (var session = driver.session()) {
            var rows = session.run("""
                    MATCH (p:CausalPath {projectionOwner:$owner})
                    RETURN p.pathId AS id, p.materialFingerprint AS fingerprint ORDER BY id
                    """, Map.of("owner", OWNER));
            return Optional.of(fingerprint(rows));
        }
    }

    @Override
    public Optional<OwnedFingerprints> fingerprintOwned() {
        try (var session = driver.session()) {
            var events = fingerprint(session.run("""
                    MATCH (e:Event {projectionOwner:$owner})
                    RETURN e.eventId AS id, e.snapshotFingerprint AS fingerprint ORDER BY id
                    """, Map.of("owner", OWNER)));
            var relations = fingerprint(session.run("""
                    MATCH (:Event {projectionOwner:$owner})-[r:CAUSES|CONTRIBUTES_TO]->(:Event {projectionOwner:$owner})
                    WHERE r.relationId IS NOT NULL
                    RETURN r.relationId AS id, r.projectionFingerprint AS fingerprint ORDER BY id
                    """, Map.of("owner", OWNER)));
            return Optional.of(new OwnedFingerprints(events, relations));
        }
    }

    private static String fingerprint(Result rows) {
        var digest = new ProjectionFingerprint();
        while (rows.hasNext()) {
            var row = rows.next();
            digest.append(
                    row.get("id").asString() + ":" + row.get("fingerprint").asString());
        }
        return digest.finish();
    }

    private static Record singleOrNull(Result result) {
        if (!result.hasNext()) return null;
        var record = result.next();
        if (result.hasNext()) throw new GraphProjectionContractException("projection business key is not unique");
        return record;
    }

    private static void assertOwnedOrAbsent(TransactionContext tx, String label, String key, String value) {
        var row = singleOrNull(tx.run(
                "MATCH (n:" + label + " {" + key + ":$value}) RETURN n.projectionOwner AS owner",
                Map.of("value", value)));
        if (row != null
                && (row.get("owner").isNull() || !OWNER.equals(row.get("owner").asString()))) {
            throw new GraphProjectionContractException(label + " business key belongs to another projection owner");
        }
    }

    private static OffsetDateTime neo4jTime(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
