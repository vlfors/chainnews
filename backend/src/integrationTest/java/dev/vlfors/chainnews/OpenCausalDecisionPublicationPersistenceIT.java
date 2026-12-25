package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPropositionSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.causality.analysisresults.OpenHypothesisInvalidated;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSettings;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzerDescriptor;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenModelAdjudication;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenHypothesisWork;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessOpenModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceLink;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshot;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationReader;
import dev.vlfors.chainnews.validation.internal.application.decision.PublishOpenCausalDecision;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.InvalidateOpenHypothesis;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        properties = {
            "chainnews.causality.enabled=false",
            "chainnews.causality.mediated-path-orchestration.enabled=false"
        })
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class OpenCausalDecisionPublicationPersistenceIT {
    @Autowired
    private CausalDecisionStore store;

    @Autowired
    private RelationDecisionPublisher publisher;

    @Autowired
    private ValidationTransactions transactions;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private CausalHypothesisLedger ledger;

    @Autowired
    private InvalidateOpenHypothesis invalidation;

    @Autowired
    private EventRelationReader relations;

    @Autowired
    private ProjectGraphChanges projector;

    @Autowired
    private GraphProjectionStore graph;

    @Autowired
    private Driver neo4j;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private OpenHypothesisWorkStore analysisWork;

    @Autowired
    private OpenModelReviewWorkStore reviewWork;

    @Autowired
    private OpenCausalDecisionReader decisions;

    @Test
    void naturalChainIsPublishedWithoutMediatedPathsOrUnnecessaryTerra() {
        var now = Instant.now();
        var a = endpoint(UUID.randomUUID(), "PRODUCTION_HALT", now.minusSeconds(90));
        var b = endpoint(UUID.randomUUID(), "SUPPLY_SHORTFALL", now.minusSeconds(60));
        var c = endpoint(UUID.randomUUID(), "PRICE_RISE", now.minusSeconds(30));
        var proposal = proposition(a.statement() + " may contribute to " + b.statement());
        var rediscovered = CausalHypothesisSnapshot.capture(
                UUID.randomUUID(), 1, a, b, proposal, "SEMANTIC", Set.of("SEMANTIC"), Set.of());
        ledger.register(rediscovered, now);
        assertThat(jdbc.sql("SELECT count(*) FROM causal_open_hypothesis_work WHERE paid_work_key=:key")
                        .param("key", rediscovered.paidWorkKey())
                        .query(Long.class)
                        .single())
                .isZero();
        var ab = ready(a, b, null, now);
        var bc = ready(b, c, "The shortfall raised prices", now);
        assertThat(jdbc.sql("SELECT count(*) FROM causal_open_hypothesis_work WHERE paid_work_key=:key")
                        .param("key", ab.paidWorkKey())
                        .query(Long.class)
                        .single())
                .isOne();
        var calls = new AtomicInteger();
        var analyzer = new RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput>() {
            @Override
            public AnalyzerDescriptor descriptor() {
                return new AnalyzerDescriptor("scripted", "v1", Map.of());
            }

            @Override
            public AnalysisBatchOutput analyze(AnalysisBatchInput input) {
                calls.incrementAndGet();
                var first = input.events().getFirst().eventType().equals(a.rawPredicate());
                var assessment = first
                        ? supported(input)
                        : new CausalAssessment(
                                null,
                                CausalAssessment.Conclusion.UNDETERMINED,
                                List.of("INSUFFICIENT_EVIDENCE"),
                                0.1,
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                "A second reading is needed.");
                var hash = ValidationFingerprint.sha256(input.batchId().toString());
                return new AnalysisBatchOutput(
                        List.of(new AnalysisBatchOutput.OutputGroup(
                                "g1",
                                List.of(new AnalysisBatchOutput.OutputPair("c1", assessment)),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of())),
                        List.of(),
                        new ProviderCall(
                                "scripted", "test", ModelRoute.STANDARD, 1, 1, 0L, 1, "stop", hash, hash, false, "{}"));
            }
        };
        var settings = Mockito.mock(AnalysisSettings.class);
        Mockito.when(settings.standardEvidencePerEvent()).thenReturn(4);
        Mockito.when(settings.maxMechanismSteps()).thenReturn(6);
        Mockito.when(settings.maxAlternativeCauses()).thenReturn(3);
        Mockito.when(settings.maxTextChars()).thenReturn(400);
        var lease = Duration.ofMinutes(1);
        var clock = now.plusSeconds(10);
        var luna = new ProcessOpenHypothesisWork(
                analysisWork, analyzer, settings, () -> clock, lease, Duration.ofSeconds(1), 2);
        assertThat(luna.runOnce().outcome()).isEqualTo(ProcessOpenHypothesisWork.Outcome.COMPLETED);
        assertThat(luna.runOnce().outcome()).isEqualTo(ProcessOpenHypothesisWork.Outcome.COMPLETED);
        assertThat(calls.get()).isEqualTo(2);
        var first = openAnalysisId(ab);
        var second = openAnalysisId(bc);
        var lunaDecision = decisions.find(first).orElseThrow();
        assertThat(lunaDecision.authoritativeTier()).isEqualTo("LUNA");
        assertThat(lunaDecision.adjudication().evidenceLevel()).isEqualTo("SUPPORTED");
        assertThat(lunaDecision.dossier().evidenceCatalog())
                .noneMatch(evidence -> "RELATION_CLAIM".equals(evidence.kind()));
        assertThat(decisions.find(second)).isEmpty();
        assertThat(jdbc.sql(
                                "SELECT analysis_id FROM causal_open_model_review_work WHERE analysis_id IN (:first,:second)")
                        .param("first", first)
                        .param("second", second)
                        .query(UUID.class)
                        .list())
                .containsExactly(second);
        var terraCalls = new AtomicInteger();
        var terra = new ProcessOpenModelReview(
                reviewWork,
                review -> {
                    terraCalls.incrementAndGet();
                    assertThat(review.tier()).isEqualTo(CausalModelTier.TERRA);
                    assertThat(review.analysisId()).isEqualTo(second);
                    var claim = bc.proposition().materialFingerprint();
                    var verdict = new FinalAdjudication(
                            CausalModelReviewOutcome.LLM_ACCEPT,
                            CausalModelRelationType.CONTRIBUTES_TO,
                            FinalAdjudication.EvidenceLevel.REPORTED,
                            FinalAdjudication.Direction.FORWARD,
                            List.of(claim),
                            List.of(claim),
                            List.of(),
                            List.of(new FinalAdjudication.MechanismStep(
                                    "Lower supply raised prices",
                                    FinalAdjudication.SupportBasis.CASE_EVIDENCE,
                                    List.of(claim))),
                            List.of(),
                            FinalAdjudication.TemporalAssessment.COMPATIBLE,
                            List.of(claim),
                            "Source reports the link.");
                    return new OpenModelAdjudication(
                            new ModelReviewVerdict(
                                    verdict.outcome(),
                                    verdict.relationType(),
                                    0.5,
                                    List.of("SOURCE_REPORT"),
                                    List.of(claim),
                                    "ordered",
                                    "supported",
                                    "none",
                                    verdict.rationale(),
                                    verdict),
                            1,
                            1,
                            0L,
                            1);
                },
                () -> clock,
                lease,
                Duration.ofSeconds(1),
                2);
        assertThat(terra.runOnce().outcome()).isEqualTo(ProcessOpenModelReview.Outcome.COMPLETED);
        assertThat(terraCalls.get()).isOne();
        assertThat(decisions.find(second).orElseThrow().authoritativeTier()).isEqualTo("TERRA");

        var publication = new PublishOpenCausalDecision(decisions, store, publisher, transactions, () -> clock, true);
        graph.ensureSchema();
        for (var endpoint : List.of(a, b, c)) graph.projectEvent(graphEvent(endpoint.eventId(), 1));
        for (var analysis : List.of(first, second)) {
            assertThat(publication.apply(UUID.randomUUID(), analysis, UUID.randomUUID()))
                    .isTrue();
            var relationId = jdbc.sql(
                            "SELECT relation_id FROM event_relations WHERE analysis_id=:id AND status='ACTIVE'")
                    .param("id", analysis)
                    .query(UUID.class)
                    .single();
            assertThat(projector
                            .relation(relations.find(relationId).orElseThrow())
                            .name())
                    .isEqualTo("APPLIED");
        }
        assertThat(jdbc.sql("""
                SELECT count(*) FROM event_relations ab JOIN event_relations bc ON ab.target_event_id=bc.source_event_id
                WHERE ab.source_event_id=:a AND ab.target_event_id=:b AND bc.target_event_id=:c
                  AND ab.status='ACTIVE' AND bc.status='ACTIVE'
                """)
                        .param("a", a.eventId())
                        .param("b", b.eventId())
                        .param("c", c.eventId())
                        .query(Long.class)
                        .single())
                .isOne();
        try (var session = neo4j.session()) {
            assertThat(session.run(
                                    """
                    MATCH (:Event {eventId:$a})-[:CONTRIBUTES_TO]->(:Event {eventId:$b})-[:CONTRIBUTES_TO]->(:Event {eventId:$c})
                    RETURN count(*) AS paths
                    """,
                                    Map.of(
                                            "a",
                                            a.eventId().toString(),
                                            "b",
                                            b.eventId().toString(),
                                            "c",
                                            c.eventId().toString()))
                            .single()
                            .get("paths")
                            .asLong())
                    .isOne();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM causal_path_jobs WHERE source_event_id IN (:a,:b)")
                        .param("a", a.eventId())
                        .param("b", b.eventId())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("""
                SELECT count(*) FROM event_relations
                WHERE source_event_id=:a AND target_event_id=:c AND status='ACTIVE'
                """)
                        .param("a", a.eventId())
                        .param("c", c.eventId())
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private UUID openAnalysisId(CausalHypothesisSnapshot snapshot) {
        return jdbc.sql("SELECT analysis_id FROM causal_open_hypothesis_assessments WHERE hypothesis_id=:id")
                .param("id", snapshot.hypothesisId())
                .query(UUID.class)
                .single();
    }

    private CausalHypothesisSnapshot ready(
            CausalEndpointSnapshot source, CausalEndpointSnapshot target, String claim, Instant now) {
        var id = UUID.randomUUID();
        var propositionId = UUID.randomUUID();
        var asserted = claim != null;
        var channel = asserted ? "EXPLICIT_PROPOSITION" : "IMPACT_EXPOSURE";
        var proposition =
                proposition(asserted ? claim : source.statement() + " may contribute to " + target.statement());
        var snapshot = CausalHypothesisSnapshot.capture(
                id,
                1,
                source,
                target,
                proposition,
                channel,
                Set.of(channel, "SEMANTIC"),
                asserted ? Set.of(propositionId) : Set.of());
        ledger.register(snapshot, now);
        jdbc.sql("""
                INSERT INTO causal_open_candidate_intake(candidate_id,binding_id,proposition_id,status,
                    source_endpoint,target_endpoint,evaluation_fingerprint,lifecycle_version,discovery_channel,
                    processing_state,correlation_id,causation_id,updated_at,hypothesis_id,completed_at)
                VALUES (:id,:binding,:proposition,'ACTIVE','{}','{}',:fingerprint,1,:channel,
                    'REGISTERED',:id,:id,:at,:id,:at)
                """)
                .param("id", id)
                .param("binding", UUID.randomUUID())
                .param("proposition", propositionId)
                .param("fingerprint", snapshot.materialFingerprint())
                .param("channel", channel)
                .param("at", Timestamp.from(now))
                .update();
        return snapshot;
    }

    private static CausalPropositionSnapshot proposition(String content) {
        return CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                content);
    }

    private static CausalAssessment supported(AnalysisBatchInput input) {
        var ids = input.evidence().stream()
                .map(AnalysisBatchInput.CatalogEvidence::ref)
                .toList();
        var links = ids.stream()
                .map(id -> new EvidenceLink(
                        id,
                        EvidenceLink.Role.MECHANISM_STATEMENT,
                        EvidenceLink.Position.SUPPORTS,
                        EvidenceLink.TargetKind.MECHANISM_STEP,
                        "s1",
                        EvidenceLink.AssertionMode.EXPLICIT,
                        EvidenceLink.Strength.STRONG,
                        "Grounded in the dossier"))
                .toList();
        return new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of("MECHANISM_GROUNDED"),
                0.2,
                List.of(new MechanismStep(
                        1,
                        "SOURCE",
                        "TARGET",
                        "Production halt reduced available supply",
                        ids,
                        MechanismStep.Support.SUPPORTED,
                        List.of())),
                links,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                "The halt removed the reported output.");
    }

    @Test
    void resolvedPublishableDecisionBecomesAnAuthoritativeEventRelationAndOutboxEvent() {
        var now = Instant.parse("2026-11-16T18:30:00Z");
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var source = endpoint(sourceEvent, "ETF_NET_OUTFLOW");
        var target = endpoint(targetEvent, "PRICE_DECLINE");
        var proposition = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "ETF outflows contributed to selling pressure");
        var snapshot = CausalHypothesisSnapshot.capture(
                UUID.randomUUID(),
                1,
                source,
                target,
                proposition,
                "EXPLICIT_PROPOSITION",
                Set.of("EXPLICIT_PROPOSITION"),
                Set.of(UUID.randomUUID()));
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.of(
                        source.evidence().getFirst().provenanceFingerprint(),
                        target.evidence().getFirst().provenanceFingerprint()));
        var claim = proposition.materialFingerprint();
        var reviewId = UUID.randomUUID();
        persistAuthoritativeReview(snapshot, dossier, analysisId, reviewId, now);
        var detail = new OpenCausalDecisionReader.Decision(
                analysisId,
                snapshot.hypothesisId(),
                "TERRA",
                "LLM_ACCEPT",
                "CONTRIBUTES_TO",
                true,
                "PUBLISHABLE",
                true,
                dossier,
                new OpenCausalDecisionReader.Adjudication(
                        reviewId,
                        2,
                        "REPORTED",
                        "FORWARD",
                        List.of(claim),
                        List.of(claim),
                        List.of(),
                        List.of(),
                        "COMPATIBLE"),
                now);
        OpenCausalDecisionReader reader = id -> id.equals(analysisId) ? Optional.of(detail) : Optional.empty();
        var useCase = new PublishOpenCausalDecision(reader, store, publisher, transactions, () -> now, true);

        assertThat(useCase.apply(UUID.randomUUID(), analysisId, UUID.randomUUID()))
                .isTrue();

        assertThat(jdbc.sql("""
                SELECT relation_type || ':' || status FROM event_relations WHERE analysis_id=:analysis
                """)
                        .param("analysis", analysisId)
                        .query(String.class)
                        .single())
                .isEqualTo("CONTRIBUTES_TO:ACTIVE");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type='EVENT_RELATION' AND event_type='relation.accepted'
                  AND aggregate_id=(SELECT relation_id FROM event_relations WHERE analysis_id=:analysis)
                """).param("analysis", analysisId).query(Long.class).single())
                .isEqualTo(1L);
    }

    @Test
    void materialRebindingRevokesPostgresDecisionAndRemovesTheNeo4jProjectionIdempotently() {
        var now = Instant.parse("2026-11-17T15:30:00Z");
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var source = endpoint(sourceEvent, "ETF_NET_OUTFLOW");
        var target = endpoint(targetEvent, "PRICE_DECLINE");
        var proposition = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "ETF outflows contributed to selling pressure");
        var openId = UUID.randomUUID();
        var first = CausalHypothesisSnapshot.capture(
                openId,
                1,
                source,
                target,
                proposition,
                "EXPLICIT_PROPOSITION",
                Set.of("EXPLICIT_PROPOSITION"),
                Set.of(UUID.randomUUID()));
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                first,
                Set.of(
                        source.evidence().getFirst().provenanceFingerprint(),
                        target.evidence().getFirst().provenanceFingerprint()));
        var claim = proposition.materialFingerprint();
        var reviewId = UUID.randomUUID();
        persistAuthoritativeReview(first, dossier, analysisId, reviewId, now);
        var detail = new OpenCausalDecisionReader.Decision(
                analysisId,
                openId,
                "TERRA",
                "LLM_ACCEPT",
                "CONTRIBUTES_TO",
                true,
                "PUBLISHABLE",
                true,
                dossier,
                new OpenCausalDecisionReader.Adjudication(
                        reviewId,
                        2,
                        "REPORTED",
                        "FORWARD",
                        List.of(claim),
                        List.of(claim),
                        List.of(),
                        List.of(),
                        "COMPATIBLE"),
                now);
        var publication = new PublishOpenCausalDecision(
                id -> id.equals(analysisId) ? Optional.of(detail) : Optional.empty(),
                store,
                publisher,
                transactions,
                () -> now,
                true);
        assertThat(publication.apply(UUID.randomUUID(), analysisId, UUID.randomUUID()))
                .isTrue();

        var relationId = jdbc.sql("SELECT relation_id FROM event_relations WHERE analysis_id=:analysis")
                .param("analysis", analysisId)
                .query(UUID.class)
                .single();
        graph.clearOwnedSubgraph();
        graph.ensureSchema();
        graph.projectEvent(graphEvent(sourceEvent, 1));
        graph.projectEvent(graphEvent(targetEvent, 1));
        assertThat(projector.relation(relations.find(relationId).orElseThrow()).name())
                .isEqualTo("APPLIED");
        assertThat(graphEdgeCount(relationId)).isOne();

        var reboundSource = CausalEndpointSnapshot.capture(
                source.endpointId(),
                source.kind(),
                source.mentionIds(),
                source.eventId(),
                source.sourceRevision() + 1,
                source.sourceContentFingerprint(),
                ValidationFingerprint.sha256("materially-different-binding"),
                source.rawPredicate(),
                source.statement(),
                source.modality(),
                source.participants(),
                source.time(),
                source.evidence(),
                source.materialVersions());
        var rebound = CausalHypothesisSnapshot.capture(
                openId,
                2,
                reboundSource,
                target,
                proposition,
                "EXPLICIT_PROPOSITION",
                Set.of("EXPLICIT_PROPOSITION", "SEMANTIC"),
                Set.of(UUID.randomUUID()));
        assertThat(ledger.register(rebound, now.plusSeconds(60)).outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REPLAY);
        var invalidated = jdbc.sql("""
                SELECT payload::text FROM outbox_events
                WHERE aggregate_id=:id AND event_type=:type ORDER BY created_at DESC LIMIT 1
                """)
                .param("id", openId)
                .param("type", OpenHypothesisInvalidated.EVENT_TYPE)
                .query(String.class)
                .optional()
                .map(value -> json.readValue(value, OpenHypothesisInvalidated.class))
                .orElseThrow();

        assertThat(invalidation.apply(invalidated)).isTrue();
        assertThat(invalidation.apply(invalidated)).isFalse();
        assertThat(jdbc.sql("SELECT status FROM event_relations WHERE relation_id=:id")
                        .param("id", relationId)
                        .query(String.class)
                        .single())
                .isEqualTo("REVOKED");
        assertThat(projector.relation(relations.find(relationId).orElseThrow()).name())
                .isEqualTo("REMOVED");
        assertThat(graphEdgeCount(relationId)).isZero();
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_id=:id AND event_type='relation.revoked'
                """).param("id", relationId).query(Long.class).single())
                .isEqualTo(1L);

        var nextAnalysis = UUID.randomUUID();
        var nextDossier = PropositionAwareDossier.capture(
                nextAnalysis,
                rebound,
                Set.of(
                        reboundSource.evidence().getFirst().provenanceFingerprint(),
                        target.evidence().getFirst().provenanceFingerprint()));
        var nextReview = UUID.randomUUID();
        persistAuthoritativeReview(rebound, nextDossier, nextAnalysis, nextReview, now.plusSeconds(120));
        var nextDetail = new OpenCausalDecisionReader.Decision(
                nextAnalysis,
                openId,
                "TERRA",
                "LLM_ACCEPT",
                "CONTRIBUTES_TO",
                true,
                "PUBLISHABLE",
                true,
                nextDossier,
                new OpenCausalDecisionReader.Adjudication(
                        nextReview,
                        2,
                        "REPORTED",
                        "FORWARD",
                        List.of(claim),
                        List.of(claim),
                        List.of(),
                        List.of(),
                        "COMPATIBLE"),
                now.plusSeconds(120));
        var savedDecisions = Map.of(analysisId, detail, nextAnalysis, nextDetail);
        var nextPublication = new PublishOpenCausalDecision(
                id -> Optional.ofNullable(savedDecisions.get(id)),
                store,
                publisher,
                transactions,
                () -> now.plusSeconds(120),
                true);
        assertThat(nextPublication.apply(UUID.randomUUID(), nextAnalysis, UUID.randomUUID()))
                .isTrue();
        assertThat(jdbc.sql("SELECT status FROM event_relations WHERE relation_id=:id")
                        .param("id", relationId)
                        .query(String.class)
                        .single())
                .isEqualTo("ACTIVE");
        assertThat(projector.relation(relations.find(relationId).orElseThrow()).name())
                .isEqualTo("APPLIED");
        assertThat(graphEdgeCount(relationId)).isOne();

        var delayedOldInvalidation = new OpenHypothesisInvalidated(
                UUID.randomUUID(),
                invalidated.openHypothesisId(),
                invalidated.hypothesisVersion(),
                invalidated.sourceEventId(),
                invalidated.targetEventId(),
                invalidated.reason(),
                invalidated.correlationId(),
                invalidated.causationId(),
                now.plusSeconds(180),
                invalidated.schemaVersion());
        assertThat(invalidation.apply(delayedOldInvalidation)).isFalse();
        assertThat(jdbc.sql("SELECT outcome FROM causal_validation_inbox WHERE message_id=:id")
                        .param("id", delayedOldInvalidation.messageId())
                        .query(String.class)
                        .single())
                .isEqualTo("STALE_OPEN_VERSION");
        assertThat(jdbc.sql("SELECT status FROM event_relations WHERE relation_id=:id")
                        .param("id", relationId)
                        .query(String.class)
                        .single())
                .isEqualTo("ACTIVE");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_id=:id AND event_type='relation.revoked'
                """).param("id", relationId).query(Long.class).single())
                .isEqualTo(1L);
    }

    private long graphEdgeCount(UUID relationId) {
        try (var session = neo4j.session()) {
            return session.run(
                            "MATCH ()-[r]->() WHERE r.relationId=$id RETURN count(r) AS count",
                            Map.of("id", relationId.toString()))
                    .single()
                    .get("count")
                    .asLong();
        }
    }

    private static EventGraphSnapshot graphEvent(UUID eventId, long version) {
        return new EventGraphSnapshot(
                new EventGraphSnapshot.EventNode(
                        eventId, "MARKET_MOVEMENT", "OCCURRED", null, null, "UNKNOWN", null, null, version, version),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                version,
                ValidationFingerprint.sha256("event|" + eventId));
    }

    private void persistAuthoritativeReview(
            CausalHypothesisSnapshot snapshot,
            PropositionAwareDossier dossier,
            UUID analysisId,
            UUID reviewId,
            Instant now) {
        var completedAt = Timestamp.from(now);
        ledger.register(snapshot, now);
        jdbc.sql("DELETE FROM causal_open_hypothesis_work WHERE hypothesis_id=:hypothesis")
                .param("hypothesis", snapshot.hypothesisId())
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_assessments(
                    analysis_id,hypothesis_id,hypothesis_version,paid_work_key,input_fingerprint,
                    assessment,provider_call,dossier_fingerprint,dossier,verification,completed_at)
                VALUES (:analysis,:hypothesis,:version,:paid,:input,'{}','{}',NULL,NULL,NULL,:completed)
                """)
                .param("analysis", analysisId)
                .param("hypothesis", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .param("paid", ValidationFingerprint.sha256("paid|" + analysisId))
                .param("input", ValidationFingerprint.sha256("input|" + analysisId))
                .param("completed", completedAt)
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_model_review_work(
                    review_id,analysis_id,hypothesis_id,hypothesis_version,tier,status,
                    attempt_count,available_at,registered_at,completed_at)
                VALUES (:review,:analysis,:hypothesis,:version,'TERRA','COMPLETED',0,:now,:now,:now)
                """)
                .param("review", reviewId)
                .param("analysis", analysisId)
                .param("hypothesis", snapshot.hypothesisId())
                .param("version", snapshot.hypothesisVersion())
                .param("now", completedAt)
                .update();
        jdbc.sql("""
                INSERT INTO causal_open_model_reviews(
                    review_id,analysis_id,tier,dossier_fingerprint,verdict,latency_ms,completed_at)
                VALUES (:review,:analysis,'TERRA',:fingerprint,'{}',0,:completed)
                """)
                .param("review", reviewId)
                .param("analysis", analysisId)
                .param("fingerprint", dossier.materialFingerprint())
                .param("completed", completedAt)
                .update();
    }

    private static CausalEndpointSnapshot endpoint(UUID eventId, String predicate) {
        return endpoint(eventId, predicate, null);
    }

    private static CausalEndpointSnapshot endpoint(UUID eventId, String predicate, Instant start) {
        var fingerprint = ValidationFingerprint.sha256(predicate);
        var time = start == null
                ? new CausalEndpointSnapshot.Time(null, null, null, "UNKNOWN", fingerprint)
                : new CausalEndpointSnapshot.Time(
                        start.toString(), start, start.plusSeconds(1), "INSTANT", fingerprint);
        return CausalEndpointSnapshot.capture(
                UUID.randomUUID(),
                CausalEndpointSnapshot.Kind.EVENT,
                List.of(UUID.randomUUID()),
                eventId,
                1,
                fingerprint,
                fingerprint,
                predicate,
                predicate.replace('_', ' '),
                "OCCURRED",
                List.of(),
                time,
                List.of(new CausalEndpointSnapshot.Evidence(
                        UUID.randomUUID(),
                        "segment-1",
                        predicate,
                        ValidationFingerprint.sha256("evidence|" + predicate))),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", 1, fingerprint)));
    }
}
