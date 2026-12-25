package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSettings;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzeCausalBatch;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzerDescriptor;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchAssembler;
import dev.vlfors.chainnews.causality.internal.application.analysis.CharacterTokenEstimator;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventContext;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupPlanner;
import dev.vlfors.chainnews.causality.internal.application.analysis.HypothesisBinding;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAssessmentPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.application.temporal.TemporalRelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExport;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationReader;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationReader;
import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFileReader;
import dev.vlfors.chainnews.validation.acceptedrelations.MediatedCausalPath;
import dev.vlfors.chainnews.validation.internal.adapter.persistence.JdbcMediatedCausalPathStore;
import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.decision.ApplyModelReview;
import dev.vlfors.chainnews.validation.internal.application.decision.DecideCausalAssessment;
import dev.vlfors.chainnews.validation.internal.application.decision.FinalVerdictActivation;
import dev.vlfors.chainnews.validation.internal.application.decision.RevokeLlmRelations;
import dev.vlfors.chainnews.validation.internal.application.port.CausalAnalysisResultLookup;
import dev.vlfors.chainnews.validation.internal.application.port.MediatedCausalPathStore;
import dev.vlfors.chainnews.validation.internal.application.port.ModelReviewApplicationAudit;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTargetSet;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.ReconcileEventIdentity;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.RegisterRelationHypotheses;
import dev.vlfors.chainnews.validation.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentNotification;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Values;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalValidationPersistenceIT {
    @Autowired
    private RegisterRelationHypotheses registerHypotheses;

    @Autowired
    private DecideCausalAssessment decide;

    @Autowired
    private ReconcileEventIdentity reconcile;

    @Autowired
    private CausalDecisionStore decisionStore;

    @Autowired
    private RelationDecisionPublisher decisionPublisher;

    @Autowired
    private CausalAnalysisResultLookup detailReader;

    @Autowired
    private ValidationTransactions validationTransactions;

    @Autowired
    private ValidationTelemetry validationTelemetry;

    @Autowired
    private RelationCaseFileReader caseFiles;

    @Autowired
    private EventRelationReader relations;

    @Autowired
    private ActiveEventRelationReader activeRelations;

    @Autowired
    private ActiveEventRelationExport export;

    @Autowired
    private RelationHypothesisExport hypotheses;

    @Autowired
    private RegisterCandidateInput causalityInput;

    @Autowired
    private CausalAnalysisStore causalityStore;

    @Autowired
    private CausalAssessmentPublisher causalityPublisher;

    @Autowired
    private CausalityTransactions causalityTransactions;

    @Autowired
    private CausalityTelemetry causalityTelemetry;

    @Autowired
    private AnalysisSettings analysisSettings;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Environment environment;

    @Autowired
    private Driver neo4j;

    @Autowired
    private ModelReviewApplicationAudit modelReviewAudit;

    @Autowired
    private CausalModelReviewStore modelReviews;

    @Autowired
    private RevokeLlmRelations revokeLlmRelations;

    private final Map<EventVersionKey, EventContext> contexts = new HashMap<>();
    private final Map<UUID, AssessmentDetail> details = new HashMap<>();

    @BeforeEach
    void isolateFromOtherWork() {
        jdbc.sql(
                        "UPDATE causal_target_groups SET status = 'COMPLETED', claimed_until = NULL WHERE status IN ('READY', 'CLAIMED')")
                .update();
    }

    @Test
    void candidateTargetSetRegistersOneStableDirectedHypothesisAndOneBindingPerDiscovery() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var candidate = UUID.randomUUID();
        var first = targetSet(target, 1, candidate, source);

        assertThat(registerHypotheses.register(first)).isEqualTo(RegisterRelationHypotheses.Outcome.REGISTERED);
        assertThat(registerHypotheses.register(first)).isEqualTo(RegisterRelationHypotheses.Outcome.DUPLICATE);
        var sameDiscovery = new ValidationTargetSet(
                UUID.randomUUID(), first.runId(), 1, target, first.pairs(), first.correlationId(), first.causationId());
        registerHypotheses.register(sameDiscovery);
        registerHypotheses.register(targetSet(target, 2, candidate, source));

        var hypothesisId = HypothesisIdentity.influence(source, target).hypothesisId();
        assertThat(count("SELECT count(*) FROM relation_hypotheses WHERE target_event_id = :id", target))
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT source_event_id FROM relation_hypotheses WHERE hypothesis_id = :id")
                        .param("id", hypothesisId)
                        .query(UUID.class)
                        .single())
                .isEqualTo(source);
        assertThat(count(
                        "SELECT count(*) FROM relation_hypothesis_discoveries WHERE hypothesis_id = :id", hypothesisId))
                .isEqualTo(2);
        var exported = hypotheses.find(hypothesisId).orElseThrow();
        assertThat(exported.candidateId()).isEqualTo(candidate);
        assertThat(exported.origin()).isEqualTo("SEARCH");
        assertThat(exported.active()).isFalse();
        assertThat(exported.hypothesisVersion()).isEqualTo(1);
        assertThat(exported.status()).isEqualTo("ACTIVE");
        assertThat(exported.decisionOutcome()).isNull();
        assertThat(exported.analysisConclusion()).isNull();
        assertThat(exported.inputFingerprint()).isNull();
        assertThat(registeredEvents(target)).hasSize(2).allSatisfy(payload -> {
            assertThat(payload.get("hypothesisId")).isEqualTo(hypothesisId.toString());
            assertThat(payload)
                    .containsKeys(
                            "candidateLifecycleVersion",
                            "evaluationFingerprint",
                            "targetGeneration",
                            "discoveryFingerprint");
        });
        assertThat(jdbc.sql("""
                SELECT DISTINCT partition_key FROM outbox_events WHERE event_type = 'relation-hypothesis.registered'
                  AND payload->>'targetEventId' = :id
                """)
                        .param("id", target.toString())
                        .query(String.class)
                        .single())
                .isEqualTo(target.toString());
    }

    @Test
    void bootstrapExportProducesTheSameHypothesesAndBindingsAsTheOnlineFlow() {
        var target = UUID.randomUUID();
        var source = UUID.randomUUID();
        var online = targetSet(target, 1, UUID.randomUUID(), source);
        registerHypotheses.register(online);
        ActiveCandidateTargetSetBootstrapReader reader =
                (cursor, size) -> new ActiveCandidateTargetSetBootstrapReader.Page(List.of(online), null);
        jdbc.sql("DELETE FROM validation_bootstrap_state").update();

        registerHypotheses.bootstrap(reader);
        registerHypotheses.bootstrap(reader);

        assertThat(registeredEvents(target)).hasSize(1);
        assertThat(count("SELECT count(*) FROM relation_hypotheses WHERE target_event_id = :id", target))
                .isEqualTo(1);
    }

    @Test
    void concurrentRegistrationOfTheSamePairCreatesOneHypothesisAndAFailedTargetSetRollsBack() throws Exception {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<Future<?>>();
            for (int index = 0; index < 4; index++) {
                var set = targetSet(target, index + 1, UUID.randomUUID(), source);
                futures.add(executor.submit(() -> {
                    start.await();
                    return registerHypotheses.register(set);
                }));
            }
            start.countDown();
            for (var future : futures) future.get(20, TimeUnit.SECONDS);
        }
        assertThat(count("SELECT count(*) FROM relation_hypotheses WHERE target_event_id = :id", target))
                .isEqualTo(1);

        var other = UUID.randomUUID();
        var broken = new ValidationTargetSet(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                other,
                List.of(
                        new ValidationTargetSet.Pair(UUID.randomUUID(), UUID.randomUUID(), 1, hex("e1")),
                        new ValidationTargetSet.Pair(UUID.randomUUID(), other, 1, hex("e2"))),
                UUID.randomUUID(),
                UUID.randomUUID());
        assertThatThrownBy(() -> registerHypotheses.register(broken)).isInstanceOf(ValidationContractException.class);
        assertThat(count("SELECT count(*) FROM relation_hypotheses WHERE target_event_id = :id", other))
                .isZero();
        assertThat(count("SELECT count(*) FROM causal_validation_inbox WHERE message_id = :id", broken.messageId()))
                .isZero();
    }

    @Test
    void candidateToCaseFileEndToEndThroughPublicContracts() {
        var target = event(100, "Reuters", "Chip prices rose after the plant outage.");
        var source = event(10, "AP", "A flood shut the chip plant.");
        var candidate = UUID.randomUUID();
        var set = targetSet(target, 1, candidate, source);
        registerHypotheses.register(set);

        // Causality receives the manifest and the binding validation published.
        var group = new TargetAnalysisGroup(
                null,
                target,
                set.runId(),
                1,
                hex("set" + target),
                1,
                1,
                List.of(new GroupPair(
                        candidate, 1, set.pairs().getFirst().evaluationFingerprint(), source, 1, 1, 1, true)),
                set.correlationId(),
                set.causationId());
        causalityInput.manifest(group, GroupOrigin.ONLINE, UUID.randomUUID());
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
        registeredEvents(target).forEach(this::deliverBinding);
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        var notification = completedNotification(group.groupId());
        assertThat(decide.handle(notification)).isEqualTo(DecideCausalAssessment.Outcome.DECIDED);
        assertThat(decide.handle(notification)).isEqualTo(DecideCausalAssessment.Outcome.DUPLICATE_MESSAGE);
        assertThat(decide.handle(copy(notification))).isEqualTo(DecideCausalAssessment.Outcome.EXISTING_DECISION);

        var hypothesisId = HypothesisIdentity.influence(source, target).hypothesisId();
        var active = activeRelations.activeForHypothesis(hypothesisId).orElseThrow();
        assertThat(active.relationType()).isEqualTo("CONTRIBUTES_TO");
        assertThat(active.relationVersion()).isEqualTo(1);
        assertThat(active.scoreKind()).isEqualTo("POLICY_SUPPORT_SCORE");
        assertThat(active.mediation()).isEqualTo("UNKNOWN");
        var path = MediatedCausalPath.capture(
                UUID.randomUUID(),
                1,
                source,
                target,
                MediatedCausalPath.Mediation.MEDIATED,
                MediatedCausalPath.Status.ACTIVE,
                active.relationId(),
                active.relationVersion(),
                List.of(
                        new MediatedCausalPath.Step(
                                1,
                                "SOURCE",
                                "SUPPLY_CHANNEL",
                                MediatedCausalPath.Proposition.capture(
                                        "CONTRIBUTES_TO", "POSITIVE", "OCCURRED", "The outage constrained supply"),
                                List.of("evidence-supply"),
                                MediatedCausalPath.Basis.CASE_EVIDENCE),
                        new MediatedCausalPath.Step(
                                2,
                                "SUPPLY_CHANNEL",
                                "TARGET",
                                MediatedCausalPath.Proposition.capture(
                                        "CONTRIBUTES_TO",
                                        "POSITIVE",
                                        "OCCURRED",
                                        "The supply constraint contributed to the price rise"),
                                List.of("evidence-price"),
                                MediatedCausalPath.Basis.CASE_EVIDENCE)),
                Instant.now());
        assertThat(new JdbcMediatedCausalPathStore(jdbc, objectMapper, ignored -> {}).save(path))
                .isEqualTo(MediatedCausalPathStore.Outcome.APPLIED);
        assertThat(activeRelations
                        .activeForHypothesis(hypothesisId)
                        .orElseThrow()
                        .mediation())
                .isEqualTo("MEDIATED");
        assertThat(count("SELECT count(*) FROM causal_decisions WHERE hypothesis_id = :id", hypothesisId))
                .isEqualTo(1);
        assertThat(outboxTypes(hypothesisId))
                .containsExactlyInAnyOrder("causal-decision.completed", "relation.accepted");
        assertThat(jdbc.sql("""
                SELECT bool_and(NOT jsonb_exists(payload, 'confidence') AND NOT payload::text LIKE '%plant%')
                FROM outbox_events WHERE partition_key = :id
                """)
                        .param("id", hypothesisId.toString())
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(jdbc.sql("SELECT analysis_id FROM relation_hypothesis_discoveries WHERE hypothesis_id = :id")
                        .param("id", hypothesisId)
                        .query(UUID.class)
                        .single())
                .isEqualTo(notification.analysisId());

        var caseFile = caseFiles.find(active.relationId()).orElseThrow();
        assertThat(caseFile.relation().mediation()).isEqualTo("MEDIATED");
        assertThat(caseFile.sourceEvent().eventId()).isEqualTo(source);
        assertThat(caseFile.recommendedRelationType()).isEqualTo("CONTRIBUTES_TO");
        assertThat(caseFile.temporal().outcome()).isEqualTo("TEMPORAL_CONFIRMED");
        assertThat(caseFile.mechanism())
                .singleElement()
                .satisfies(step -> assertThat(step.support()).isEqualTo("SUPPORTED"));
        assertThat(caseFile.supportingEvidence()).isNotEmpty().allSatisfy(evidence -> {
            assertThat(evidence.articleId()).isNotNull();
            assertThat(evidence.mentionId()).isNotNull();
            assertThat(evidence.statement()).isEqualTo("A flood shut the chip plant.");
        });
        assertThat(caseFile.decision().reasonCodes()).contains("ACCEPTED_CONTRIBUTION_SUPPORTED");
    }

    @Test
    void lifecycleAcceptsSupersedesDefersAndRevokesWithFullHistory() {
        var pair = registeredPair();
        var decider = deciderWithDetails();

        decider.handle(notify(detail(pair, 1, d -> {})));
        var relationId = EventRelation.idOf(pair.hypothesisId());
        // REL-59: each re-analysis below brings changed pair facts, a reason to revise a final decision.
        decider.handle(notify(detail(pair, 2, d -> {
            d.put("conclusion", "UNDETERMINED");
            d.put("sourceFacts", hex("fs2"));
        })));
        assertThat(latestDecisionReason(pair)).contains("UNDETERMINED_REQUIRES_REVIEW");
        assertThat(relations.find(relationId).orElseThrow().relationVersion()).isEqualTo(1);
        decider.handle(notify(detail(pair, 3, d -> d.put("sourceFacts", hex("fs3")))));
        assertThat(relations.find(relationId).orElseThrow().relationVersion()).isEqualTo(2);
        // A fully supported CAUSES assessment supersedes the previous CONTRIBUTES_TO relation.
        decider.handle(notify(detail(pair, 4, d -> {
            d.put("type", "CAUSES");
            d.put("sourceFacts", hex("fs4"));
        })));
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId()).orElseThrow().relationType())
                .isEqualTo("CAUSES");
        decider.handle(notify(detail(pair, 5, d -> {
            d.put("sourceFacts", hex("fs5"));
            d.put("conclusion", "NOT_SUPPORTED");
            d.put("type", null);
            d.put("reasons", List.of("TEMPORAL_INCOMPATIBLE"));
            d.put("temporalIncompatible", true);
        })));

        assertThat(latestDecisionReason(pair)).contains("TEMPORAL_INCOMPATIBLE");
        var history = relations.history(relationId);
        assertThat(history)
                .extracting(
                        EventRelationView::relationVersion,
                        EventRelationView::decisionVersion,
                        EventRelationView::relationType,
                        EventRelationView::status)
                .containsExactly(
                        tuple(1L, 1L, "CONTRIBUTES_TO", "SUPERSEDED"),
                        tuple(2L, 3L, "CONTRIBUTES_TO", "SUPERSEDED"),
                        tuple(3L, 4L, "CAUSES", "SUPERSEDED"),
                        tuple(4L, 5L, "CAUSES", "REVOKED"));
        assertThat(relations.find(relationId).orElseThrow().status()).isEqualTo("REVOKED");
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).isEmpty();
        assertThat(jdbc.sql("""
                SELECT string_agg(outcome, ',' ORDER BY decision_version) FROM causal_decisions WHERE hypothesis_id = :id
                """)
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("ACCEPT,DEFER,ACCEPT,ACCEPT,REJECT");
        assertThat(outboxTypes(pair.hypothesisId()))
                .filteredOn(type -> type.startsWith("relation."))
                .containsExactlyInAnyOrder(
                        "relation.accepted", "relation.superseded", "relation.superseded", "relation.revoked");

        var stale = decider.handle(notify(detail(pair, 2, d -> d.put("analysis", UUID.randomUUID()))));
        assertThat(stale).isEqualTo(DecideCausalAssessment.Outcome.STALE_GENERATION);
        assertThat(relations.history(relationId)).isEqualTo(history);
    }

    /** REL-59: a re-analysis that changes nothing about the pair keeps the final decision and asks no model. */
    @Test
    void finalDecisionStandsWhenAReanalysisBringsNoRevisionReason() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        decider.handle(notify(detail(pair, 1, d -> {})));
        var relationId = EventRelation.idOf(pair.hypothesisId());

        // Same pair facts and claims; only the group around it was re-analysed and the model now hesitates.
        var kept = decider.handle(notify(detail(pair, 2, d -> d.put("conclusion", "UNDETERMINED"))));
        assertThat(kept).isEqualTo(DecideCausalAssessment.Outcome.KEPT_FINAL_DECISION);
        assertThat(jdbc.sql("""
                SELECT string_agg(outcome, ',' ORDER BY decision_version) FROM causal_decisions WHERE hypothesis_id = :id
                """)
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("ACCEPT");
        assertThat(relations.find(relationId).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(outboxTypes(pair.hypothesisId())).noneMatch(type -> type.startsWith("causal-model-review"));

        // Changed source facts are a reason: the decision is revised and the revision is recorded with it.
        decider.handle(notify(detail(pair, 3, d -> {
            d.put("conclusion", "UNDETERMINED");
            d.put("sourceFacts", hex("fs3"));
        })));
        assertThat(jdbc.sql("""
                SELECT string_agg(outcome || ':' || reasons::text, ',' ORDER BY recorded_at)
                FROM causal_decision_revisions WHERE hypothesis_id = :id
                """)
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("KEPT:[],REVISED:[\"NEW_EVIDENCE\"]");
        assertThat(jdbc.sql("""
                SELECT string_agg(outcome, ',' ORDER BY decision_version) FROM causal_decisions WHERE hypothesis_id = :id
                """)
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("ACCEPT,DEFER");
    }

    @Test
    void olderAssessmentContractsNeverCreateOrChangeARelation() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        var v2 = detail(pair, 1, d -> {});
        var olderNotification = new AssessmentNotification(
                UUID.randomUUID(),
                1,
                v2.analysisId(),
                null,
                null,
                0,
                null,
                null,
                0,
                null,
                null,
                null,
                null,
                UUID.randomUUID(),
                null);
        assertThat(decider.handle(olderNotification)).isEqualTo(DecideCausalAssessment.Outcome.IGNORED_UNSUPPORTED);

        var v1 = new AssessmentDetail(
                1,
                v2.analysisId(),
                null,
                null,
                v2.candidateId(),
                v2.candidateLifecycleVersion(),
                v2.evaluationFingerprint(),
                v2.runId(),
                v2.targetGeneration(),
                v2.sourceEventId(),
                v2.targetEventId(),
                null,
                null,
                v2.inputFingerprint(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "PASSED",
                Instant.now());
        details.put(v1.analysisId(), v1);
        var notification = notify(v2);
        assertThat(decider.handle(notification)).isEqualTo(DecideCausalAssessment.Outcome.DECIDED);

        assertThat(jdbc.sql(
                                "SELECT outcome || ':' || (reason_codes->>0) FROM causal_decisions WHERE hypothesis_id = :id")
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("DEFER:ASSESSMENT_CONTRACT_UNSUPPORTED");
        assertThat(count("SELECT count(*) FROM event_relations WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
    }

    @Test
    void rejectionWithoutAnActiveRelationIsAHypothesisLevelEvent() {
        var pair = registeredPair();
        deciderWithDetails().handle(notify(detail(pair, 1, d -> {
            d.put("conclusion", "NOT_SUPPORTED");
            d.put("type", null);
            d.put("reasons", List.of("TEMPORAL_INCOMPATIBLE"));
            d.put("temporalIncompatible", true);
        })));

        var rejected = jdbc.sql("""
                SELECT aggregate_type || ':' || aggregate_id || ':' || aggregate_version FROM outbox_events
                WHERE event_type = 'relation.rejected' AND partition_key = :id
                """)
                .param("id", pair.hypothesisId().toString())
                .query(String.class)
                .single();
        assertThat(rejected).isEqualTo("RELATION_HYPOTHESIS:" + pair.hypothesisId() + ":1");
        assertThat(jdbc.sql(
                                "SELECT jsonb_exists(payload, 'relationId') FROM outbox_events WHERE event_type = 'relation.rejected' AND partition_key = :id")
                        .param("id", pair.hypothesisId().toString())
                        .query(Boolean.class)
                        .single())
                .isFalse();
    }

    @Test
    void concurrentDecisionsOfOneHypothesisGetDistinctMonotonicVersions() throws Exception {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        var notifications = List.of(
                notify(detail(pair, 1, d -> d.put("candidate", UUID.randomUUID()))),
                notify(detail(pair, 2, d -> d.put("candidate", UUID.randomUUID()))),
                notify(detail(pair, 3, d -> d.put("candidate", UUID.randomUUID()))));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(3)) {
            var futures = notifications.stream()
                    .map(notification -> executor.submit(() -> {
                        start.await();
                        return decider.handle(notification);
                    }))
                    .toList();
            start.countDown();
            for (var future : futures) future.get(20, TimeUnit.SECONDS);
        }
        var versions = jdbc.sql("SELECT decision_version FROM causal_decisions WHERE hypothesis_id = :id ORDER BY 1")
                .param("id", pair.hypothesisId())
                .query(Long.class)
                .list();
        assertThat(versions).isSubsetOf(1L, 2L, 3L).doesNotHaveDuplicates().startsWith(1L);
        assertThat(jdbc.sql("SELECT latest_decision_version FROM relation_hypotheses WHERE hypothesis_id = :id")
                        .param("id", pair.hypothesisId())
                        .query(Long.class)
                        .single())
                .isEqualTo(versions.getLast());
    }

    @Test
    void lateModelVerdictForASupersededDecisionIsAuditedAsStaleAndChangesNothing() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        decider.handle(notify(detail(pair, 1, d -> d.put("conclusion", "UNDETERMINED"))));
        var superseded = latestDecisionId(pair);
        decider.handle(notify(detail(pair, 2, d -> d.put("conclusion", "UNDETERMINED"))));
        var current = latestDecisionId(pair);
        var late = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, "a1");

        // Production edges enabled: even then a verdict on an older decision must not touch the relation.
        assertThat(applyModelReview(false)
                        .apply(modelInput(late, superseded, pair, ApplyModelReview.ModelOutcome.LLM_ACCEPT)))
                .isFalse();

        assertThat(applicationOutcome(late)).isEqualTo("STALE");
        assertThat(applicationRuntimeManifest(late))
                .containsEntry("version", "effective-causal-runtime-v1")
                .containsKey("effective");
        assertThat(applicationRuntimeFingerprint(late))
                .isEqualTo(String.valueOf(applicationRuntimeManifest(late).get("fingerprint")));
        assertThat(decisionRuntimeFingerprint(current))
                .isNotBlank()
                .isEqualTo(String.valueOf(decisionRuntimeManifest(current).get("fingerprint")));
        assertThat(latestDecisionId(pair)).isEqualTo(current);
        assertThat(count(
                        "SELECT count(*) FROM causal_decisions WHERE hypothesis_id = :id AND authority = 'LLM'",
                        pair.hypothesisId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM event_relations WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
        assertThat(outboxTypes(pair.hypothesisId())).noneMatch(type -> type.startsWith("relation."));
    }

    @Test
    void concurrentModelVerdictsForOneDecisionApplyExactlyOnce() throws Exception {
        var pair = registeredPair();
        deciderWithDetails().handle(notify(detail(pair, 1, d -> d.put("conclusion", "UNDETERMINED"))));
        var prior = latestDecisionId(pair);
        var accept = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, "b1");
        var reject = modelReview(pair, CausalModelReviewOutcome.LLM_REJECT, "b2");
        var applier = applyModelReview(false);
        var start = new CountDownLatch(1);
        List<Boolean> applied;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures = List.of(
                    executor.submit(() -> {
                        start.await();
                        return applier.apply(modelInput(accept, prior, pair, ApplyModelReview.ModelOutcome.LLM_ACCEPT));
                    }),
                    executor.submit(() -> {
                        start.await();
                        return applier.apply(modelInput(reject, prior, pair, ApplyModelReview.ModelOutcome.LLM_REJECT));
                    }));
            start.countDown();
            applied = List.of(
                    futures.get(0).get(20, TimeUnit.SECONDS), futures.get(1).get(20, TimeUnit.SECONDS));
        }

        assertThat(applied).containsExactlyInAnyOrder(true, false);
        var winner = applied.get(0) ? accept : reject;
        assertThat(applicationOutcome(winner)).isEqualTo("APPLIED");
        assertThat(applicationOutcome(winner == accept ? reject : accept)).isEqualTo("STALE");
        assertThat(jdbc.sql("""
                SELECT review_id FROM causal_decisions WHERE hypothesis_id = :id AND authority = 'LLM'
                """)
                        .param("id", pair.hypothesisId())
                        .query(UUID.class)
                        .list())
                .containsExactly(winner.reviewId());
        assertThat(count("SELECT count(*) FROM event_relation_versions WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isEqualTo(winner == accept ? 1 : 0);
    }

    @Test
    void killSwitchStopsLlmEdgeChangesWithoutTouchingExistingEdgesOrHistory() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        decider.handle(notify(detail(pair, 1, d -> d.put("conclusion", "UNDETERMINED"))));
        var accept = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, "c1");
        assertThat(applyModelReview(false)
                        .apply(modelInput(
                                accept, latestDecisionId(pair), pair, ApplyModelReview.ModelOutcome.LLM_ACCEPT)))
                .isTrue();
        var edge = activeRelations.activeForHypothesis(pair.hypothesisId()).orElseThrow();

        // Kill switch: adjudication-shadow-mode back to true. LLM verdicts are still recorded, never applied to edges.
        decider.handle(notify(detail(pair, 2, d -> {
            d.put("conclusion", "UNDETERMINED");
            d.put("sourceFacts", hex("fs2"));
        })));
        var reject = modelReview(pair, CausalModelReviewOutcome.LLM_REJECT, "c2");
        assertThat(applyModelReview(true)
                        .apply(modelInput(
                                reject, latestDecisionId(pair), pair, ApplyModelReview.ModelOutcome.LLM_REJECT)))
                .isTrue();

        assertThat(jdbc.sql("""
                SELECT string_agg(outcome || ':' || authority, ',' ORDER BY decision_version)
                FROM causal_decisions WHERE hypothesis_id = :id
                """)
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("DEFER:POLICY,ACCEPT:LLM,DEFER:POLICY,REJECT:LLM");
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).contains(edge);
        assertThat(count("SELECT count(*) FROM event_relation_versions WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isEqualTo(1);
        assertThat(outboxTypes(pair.hypothesisId()))
                .filteredOn(type -> type.startsWith("relation."))
                .containsExactly("relation.accepted");
    }

    @Test
    void operatorRollbackRevokesOnlyLlmCreatedRelationsAndKeepsHistory() {
        var since = Instant.now().minusMillis(1);
        var decider = deciderWithDetails();
        var first = registeredPair();
        var second = registeredPair();
        var byPolicy = registeredPair();
        var firstReview = llmAcceptedRelation(first, decider, "d1");
        llmAcceptedRelation(second, decider, "d2");
        decider.handle(notify(detail(byPolicy, 1, d -> {})));
        var policyRelation =
                activeRelations.activeForHypothesis(byPolicy.hypothesisId()).orElseThrow();

        var byReview = revokeLlmRelations.revoke(
                new RevokeLlmRelations.Filter(firstReview.reviewId(), since, null, 100), UUID.randomUUID());
        assertThat(byReview).isEqualTo(new RevokeLlmRelations.Result(1, 1, false));
        assertThat(activeRelations.activeForHypothesis(first.hypothesisId())).isEmpty();
        assertThat(activeRelations.activeForHypothesis(second.hypothesisId())).isPresent();

        var rest = revokeLlmRelations.revoke(new RevokeLlmRelations.Filter(null, since, null, 100), UUID.randomUUID());
        assertThat(rest.revoked()).isEqualTo(1);
        assertThat(activeRelations.activeForHypothesis(second.hypothesisId())).isEmpty();
        assertThat(activeRelations.activeForHypothesis(byPolicy.hypothesisId()))
                .as("policy relation untouched")
                .contains(policyRelation);
        assertThat(revokeLlmRelations.revoke(new RevokeLlmRelations.Filter(null, since, null, 100), UUID.randomUUID()))
                .as("idempotent")
                .isEqualTo(new RevokeLlmRelations.Result(0, 0, false));

        assertThat(jdbc.sql("""
                SELECT string_agg(status || ':' || change_cause, ',' ORDER BY relation_version)
                FROM event_relation_versions WHERE hypothesis_id = :id
                """)
                        .param("id", first.hypothesisId())
                        .query(String.class)
                        .single())
                .endsWith(",REVOKED:" + RevokeLlmRelations.CAUSE);
        assertThat(jdbc.sql("""
                SELECT string_agg(outcome || ':' || authority, ',' ORDER BY decision_version)
                FROM causal_decisions WHERE hypothesis_id = :id
                """)
                        .param("id", first.hypothesisId())
                        .query(String.class)
                        .single())
                .as("no decision is written; the LLM decision stays in history")
                .isEqualTo("DEFER:POLICY,ACCEPT:LLM");
        assertThat(outboxTypes(first.hypothesisId()))
                .filteredOn(type -> type.startsWith("relation."))
                .containsExactlyInAnyOrder("relation.accepted", "relation.revoked");
    }

    /** Policy defers, then a Terra accept applied with production edges creates the relation. */
    private CausalModelReview llmAcceptedRelation(Pair pair, DecideCausalAssessment decider, String seed) {
        decider.handle(notify(detail(pair, 1, d -> d.put("conclusion", "UNDETERMINED"))));
        var review = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, seed);
        assertThat(applyModelReview(false)
                        .apply(modelInput(
                                review, latestDecisionId(pair), pair, ApplyModelReview.ModelOutcome.LLM_ACCEPT)))
                .isTrue();
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).isPresent();
        return review;
    }

    @Test
    void failingOutboxRollsBackDecisionAndRelationTogether() {
        var pair = registeredPair();
        var failing = new RelationDecisionPublisher() {
            @Override
            public void decisionCompleted(
                    CausalDecision decision,
                    RelationHypothesis hypothesis,
                    EventRelation relation,
                    UUID correlationId) {
                decisionPublisher.decisionCompleted(decision, hypothesis, relation, correlationId);
            }

            @Override
            public void relationChanged(RelationLifecycle.Change change, EventRelation relation, UUID correlationId) {
                throw new IllegalStateException("outbox unavailable");
            }

            @Override
            public void relationRejected(CausalDecision decision, RelationHypothesis hypothesis, UUID correlationId) {}
        };
        var decider = new DecideCausalAssessment(
                decisionStore,
                analysisId -> Optional.ofNullable(details.get(analysisId)),
                failing,
                validationTransactions,
                Instant::now,
                validationTelemetry);

        assertThatThrownBy(() -> decider.handle(notify(detail(pair, 1, d -> {}))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("SELECT count(*) FROM causal_decisions WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM event_relations WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
        assertThat(outboxTypes(pair.hypothesisId())).isEmpty();
    }

    @Test
    void graphCycleGuardDefersReverseAndLongCyclesAndAllowsActivationAfterRevocation() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var c = UUID.randomUUID();
        var ab = registeredPair(a, b);
        var ba = registeredPair(b, a);
        var bc = registeredPair(b, c);
        var ca = registeredPair(c, a);
        var decider = deciderWithDetails();

        decider.handle(notify(detail(ab, 1, ignored -> {})));
        decider.handle(notify(detail(ba, 1, ignored -> {})));

        assertThat(activeRelations.activeForHypothesis(ab.hypothesisId())).isPresent();
        assertThat(activeRelations.activeForHypothesis(ba.hypothesisId())).isEmpty();
        assertThat(latestDecisionReason(ba)).contains("GRAPH_CYCLE_DETECTED");

        decider.handle(notify(detail(bc, 1, ignored -> {})));
        decider.handle(notify(detail(ca, 1, ignored -> {})));

        assertThat(activeRelations.activeForHypothesis(bc.hypothesisId())).isPresent();
        assertThat(activeRelations.activeForHypothesis(ca.hypothesisId())).isEmpty();
        assertThat(latestDecisionReason(ca)).contains("GRAPH_CYCLE_DETECTED");

        validationTransactions.inTransaction(() -> {
            var revoked = RelationLifecycle.revokeWithoutDecision(
                    decisionStore.currentRelation(bc.hypothesisId()), Instant.now());
            decisionStore.appendRelationVersion(revoked.version(), "GRAPH_CYCLE_TEST_REVOKE", Instant.now());
            return null;
        });
        decider.handle(notify(detail(ca, 2, ignored -> {})));

        assertThat(activeRelations.activeForHypothesis(ca.hypothesisId())).isPresent();
    }

    @Test
    void concurrentOppositeActivationsCannotCommitACycle() throws Exception {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var ab = registeredPair(a, b);
        var ba = registeredPair(b, a);
        var abDetail = detail(ab, 1, ignored -> {});
        var baDetail = detail(ba, 1, ignored -> {});
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return deciderWithDetails().handle(notify(abDetail));
            });
            var second = executor.submit(() -> {
                start.await();
                return deciderWithDetails().handle(notify(baDetail));
            });
            start.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(DecideCausalAssessment.Outcome.DECIDED);
            assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(DecideCausalAssessment.Outcome.DECIDED);
        }

        assertThat(jdbc.sql("""
                SELECT count(*) FROM event_relations
                WHERE status = 'ACTIVE' AND hypothesis_id IN (:first, :second)
                """)
                        .param("first", ab.hypothesisId())
                        .param("second", ba.hypothesisId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_decisions
                WHERE outcome = 'DEFER' AND reason_codes @> '["GRAPH_CYCLE_DETECTED"]'::jsonb
                  AND hypothesis_id IN (:first, :second)
                """)
                        .param("first", ab.hypothesisId())
                        .param("second", ba.hypothesisId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void historyRowsAreImmutable() {
        var pair = registeredPair();
        deciderWithDetails().handle(notify(detail(pair, 1, d -> {})));

        assertThatThrownBy(() -> jdbc.sql("UPDATE causal_decisions SET outcome = 'DEFER' WHERE hypothesis_id = :id")
                        .param("id", pair.hypothesisId())
                        .update())
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM event_relation_versions WHERE hypothesis_id = :id")
                        .param("id", pair.hypothesisId())
                        .update())
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.sql(
                                "UPDATE relation_hypotheses SET source_event_id = :other WHERE hypothesis_id = :id")
                        .param("other", UUID.randomUUID())
                        .param("id", pair.hypothesisId())
                        .update())
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> validationTransactions.inTransaction(() -> {
                    jdbc.sql("""
                    INSERT INTO event_relation_versions (
                        relation_id, relation_version, hypothesis_id, source_event_id, target_event_id, relation_type,
                        status, decision_id, decision_version, analysis_id, target_generation, support_score,
                        scoring_policy_version, decision_policy_version, valid_from, valid_until, supersedes_version,
                        change_cause, created_at
                    ) SELECT relation_id, 2, hypothesis_id, source_event_id, target_event_id, relation_type, status,
                        decision_id, decision_version, analysis_id, target_generation, support_score,
                        scoring_policy_version, decision_policy_version, valid_from, valid_until, 1, 'TEST', now()
                    FROM event_relation_versions WHERE hypothesis_id = :id AND relation_version = 1
                    """).param("id", pair.hypothesisId()).update();
                    jdbc.sql("""
                    UPDATE event_relations SET relation_version = 2, supersedes_version = 1,
                        support_score = support_score / 2 WHERE hypothesis_id = :id
                    """).param("id", pair.hypothesisId()).update();
                    return null;
                }))
                .hasMessageContaining("differs from its history");
    }

    @Test
    void unregisteredHypothesisAndHeaderConflictsArePermanentErrors() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        var detail = detail(pair, 1, d -> d.put("hypothesis", UUID.randomUUID()));
        assertThatThrownBy(() -> decider.handle(notify(detail))).isInstanceOf(ValidationContractException.class);

        var good = detail(pair, 1, d -> {});
        var forged = notify(good);
        var conflicting = new AssessmentNotification(
                forged.messageId(),
                2,
                forged.analysisId(),
                forged.hypothesisId(),
                forged.candidateId(),
                forged.candidateLifecycleVersion(),
                forged.evaluationFingerprint(),
                forged.runId(),
                forged.targetGeneration() + 1,
                forged.sourceEventId(),
                forged.targetEventId(),
                forged.inputFingerprint(),
                forged.contextFingerprint(),
                forged.correlationId(),
                forged.causationId());
        assertThatThrownBy(() -> decider.handle(conflicting)).isInstanceOf(ValidationContractException.class);
        assertThat(count("SELECT count(*) FROM causal_decisions WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
    }

    @Test
    void assessmentWithoutItsExactPreRegisteredDiscoveryIsAContractError() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        var detail = detail(pair, 2, values -> {
            values.put("register", false);
            values.put("run", UUID.randomUUID());
        });

        assertThatThrownBy(() -> decider.handle(notify(detail)))
                .isInstanceOf(ValidationContractException.class)
                .hasMessageContaining("pre-registered discovery");
        assertThat(count("SELECT count(*) FROM causal_decisions WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
    }

    @Test
    void reconciliationKeepsTheOldHypothesisRevokesItsRelationAndCarriesNoAccept() {
        var pair = registeredPair();
        deciderWithDetails().handle(notify(detail(pair, 1, d -> {})));
        var canonicalTarget = UUID.randomUUID();

        var result = reconcile.reconcile(
                pair.hypothesisId(), pair.source(), canonicalTarget, "EVENT_MERGED", 7, UUID.randomUUID());
        var again = reconcile.reconcile(
                pair.hypothesisId(), pair.source(), canonicalTarget, "EVENT_MERGED", 7, UUID.randomUUID());

        assertThat(result.recorded()).isTrue();
        assertThat(result.relationRevoked()).isTrue();
        assertThat(again.recorded()).isFalse();
        assertThat(result.newHypothesisId())
                .isEqualTo(HypothesisIdentity.influence(pair.source(), canonicalTarget)
                        .hypothesisId());
        assertThat(jdbc.sql("SELECT target_event_id FROM relation_hypotheses WHERE hypothesis_id = :id")
                        .param("id", pair.hypothesisId())
                        .query(UUID.class)
                        .single())
                .isEqualTo(pair.target());
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).isEmpty();
        assertThat(activeRelations.activeForHypothesis(result.newHypothesisId()))
                .isEmpty();
        assertThat(jdbc.sql("SELECT status FROM relation_hypotheses WHERE hypothesis_id = :id")
                        .param("id", result.newHypothesisId())
                        .query(String.class)
                        .single())
                .isEqualTo("ACTIVE");
    }

    @Test
    void exportPagesTheCompleteActiveSetDeterministically() {
        var decider = deciderWithDetails();
        var accepted = new ArrayList<UUID>();
        for (int index = 0; index < 5; index++) {
            var pair = registeredPair();
            decider.handle(notify(detail(pair, 1, d -> {})));
            accepted.add(EventRelation.idOf(pair.hypothesisId()));
        }
        var handle = export.open();
        try {
            var exported = new ArrayList<UUID>();
            String cursor = null;
            do {
                var page = export.read(handle.exportId(), cursor, 2);
                assertThat(page.items().size()).isLessThanOrEqualTo(2);
                assertThat(page.exportId()).isEqualTo(handle.exportId());
                assertThat(page.watermark()).isEqualTo(handle.watermark()).isNotBlank();
                assertThat(page.pageFingerprint()).matches("[0-9a-f]{64}");
                page.items().forEach(item -> {
                    assertThat(item.status()).isEqualTo("ACTIVE");
                    exported.add(item.relationId());
                });
                cursor = page.nextCursor();
            } while (cursor != null);

            // PostgreSQL UUID order is unsigned, i.e. the order of the canonical string form.
            assertThat(exported)
                    .doesNotHaveDuplicates()
                    .isSortedAccordingTo(Comparator.comparing(UUID::toString))
                    .containsAll(accepted);
            assertThat(exported)
                    .hasSize((int) (long) jdbc.sql("SELECT count(*) FROM event_relations WHERE status = 'ACTIVE'")
                            .query(Long.class)
                            .single());
        } finally {
            export.close(handle.exportId());
        }
    }

    @Test
    void exportKeepsOneSnapshotPerExportIdWhileRelationsChange() {
        var decider = deciderWithDetails();
        decider.handle(notify(detail(registeredPair(), 1, d -> {})));
        var handle = export.open();
        try {
            var before = readAll(handle.exportId());

            var later = registeredPair();
            decider.handle(notify(detail(later, 1, d -> {})));
            var laterId = EventRelation.idOf(later.hypothesisId());

            assertThat(readAll(handle.exportId())).isEqualTo(before).doesNotContain(laterId);
            var fresh = export.open();
            try {
                assertThat(fresh.watermark()).isNotEqualTo(handle.watermark());
                assertThat(readAll(fresh.exportId())).contains(laterId);
            } finally {
                export.close(fresh.exportId());
            }
        } finally {
            export.close(handle.exportId());
        }
    }

    @Test
    void exportReturnsEmptyLastPageAndRejectsForeignCursorAndClosedExport() {
        var decider = deciderWithDetails();
        decider.handle(notify(detail(registeredPair(), 1, d -> {})));
        var first = export.open();
        var second = export.open();
        try {
            // Opaque cursor positioned after every relation id; it pins the format only in this test.
            var afterAll = Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString((first.exportId() + "/ffffffff-ffff-ffff-ffff-ffffffffffff").getBytes());
            var empty = export.read(first.exportId(), afterAll, 10);
            assertThat(empty.items()).isEmpty();
            assertThat(empty.nextCursor()).isNull();
            assertThat(empty.pageFingerprint()).matches("[0-9a-f]{64}");

            var cursorOfFirst = export.read(first.exportId(), null, 1).nextCursor();
            assertThat(cursorOfFirst).isNotNull();
            assertThatThrownBy(() -> export.read(second.exportId(), cursorOfFirst, 1))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> export.read(first.exportId(), null, ActiveEventRelationExport.MAX_PAGE_SIZE + 1))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            export.close(first.exportId());
            export.close(second.exportId());
        }
        assertThatThrownBy(() -> export.read(first.exportId(), null, 1)).isInstanceOf(IllegalStateException.class);
    }

    private List<UUID> readAll(String exportId) {
        var ids = new ArrayList<UUID>();
        String cursor = null;
        do {
            var page = export.read(exportId, cursor, 2);
            page.items().forEach(item -> ids.add(item.relationId()));
            cursor = page.nextCursor();
        } while (cursor != null);
        return ids;
    }

    @Test
    void shadowAcceptStaysAuditableAndCreatesNoRelationAcrossReplayAndANewerDecision() {
        assertThat(environment.getProperty("chainnews.causality.adjudication-shadow-mode"))
                .isEqualTo("true");
        assertThat(environment.getProperty("chainnews.causality.adjudication-production-edges-enabled"))
                .isEqualTo("false");
        var pair = registeredPair();
        var decider = deciderWithDetails();
        decider.handle(notify(detail(pair, 1, change -> change.put("conclusion", "UNDETERMINED"))));
        var accept = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, hex("shadow"));
        var shadow = applyModelReview(true);
        var input = finalInput(accept, latestDecisionId(pair), pair);

        assertThat(shadow.applyFinal(input)).isTrue();
        assertThat(shadow.applyFinal(input)).as("replay").isFalse();
        assertThat(authorityTrail(pair)).contains("ACCEPT:LLM");
        assertNoActiveCausalEdge(pair);

        decider.handle(notify(detail(pair, 2, change -> {
            change.put("conclusion", "UNDETERMINED");
            change.put("sourceFacts", hex("fs2"));
        })));
        var later = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, hex("later"));
        assertThat(shadow.applyFinal(finalInput(later, latestDecisionId(pair), pair)))
                .isTrue();
        assertThat(authorityTrail(pair)).contains("ACCEPT:LLM", "ACCEPT:LLM");
        assertNoActiveCausalEdge(pair);
    }

    @Test
    void theSameFinalAcceptCreatesARelationOnlyWhenProductionPublicationIsEnabled() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        decider.handle(notify(detail(pair, 1, change -> change.put("conclusion", "UNDETERMINED"))));
        var accept = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, hex("production-final"));

        assertThat(applyModelReview(false).applyFinal(finalInput(accept, latestDecisionId(pair), pair)))
                .isTrue();

        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).isPresent();
        assertThat(count("SELECT count(*) FROM event_relations WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isEqualTo(1);
        assertThat(outboxTypes(pair.hypothesisId()))
                .filteredOn(type -> type.startsWith("relation."))
                .containsExactly("relation.accepted");
    }

    @Test
    void delayedFinalAcceptForASupersededDecisionCannotPublish() {
        var pair = registeredPair();
        var decider = deciderWithDetails();
        decider.handle(notify(detail(pair, 1, change -> change.put("conclusion", "UNDETERMINED"))));
        var oldDecision = latestDecisionId(pair);
        var late = modelReview(pair, CausalModelReviewOutcome.LLM_ACCEPT, hex("delayed-final"));
        decider.handle(notify(detail(pair, 2, change -> {
            change.put("conclusion", "UNDETERMINED");
            change.put("sourceFacts", hex("newer-material"));
        })));

        assertThat(applyModelReview(false).applyFinal(finalInput(late, oldDecision, pair)))
                .isFalse();

        assertNoActiveCausalEdge(pair);
        assertThat(count(
                        "SELECT count(*) FROM causal_decisions WHERE hypothesis_id = :id AND authority = 'LLM'",
                        pair.hypothesisId()))
                .isZero();
    }

    // ---------------------------------------------------------------- helpers

    private void assertNoActiveCausalEdge(Pair pair) {
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).isEmpty();
        assertThat(count("SELECT count(*) FROM event_relations WHERE hypothesis_id = :id", pair.hypothesisId()))
                .isZero();
        assertThat(outboxTypes(pair.hypothesisId()))
                .filteredOn(type -> type.startsWith("relation."))
                .isEmpty();
        try (var session = neo4j.session()) {
            var edges = session.run(
                            """
                    MATCH (s:Event {eventId:$source})-[r:CAUSES|CONTRIBUTES_TO]->(t:Event {eventId:$target})
                    RETURN count(r) AS n
                    """,
                            Values.parameters(
                                    "source",
                                    pair.source().toString(),
                                    "target",
                                    pair.target().toString()))
                    .single()
                    .get("n")
                    .asLong();
            assertThat(edges).isZero();
        }
    }

    private static ApplyModelReview.FinalInput finalInput(CausalModelReview review, UUID priorDecisionId, Pair pair) {
        var quote = "The source event contributed to the target event.";
        var proof = new FinalVerdictActivation.EvidenceProof(
                "E1",
                pair.source(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                hex(quote),
                0,
                quote.length(),
                hex(quote),
                null,
                null,
                null,
                null,
                true);
        return new ApplyModelReview.FinalInput(
                review.reviewId(),
                priorDecisionId,
                pair.hypothesisId(),
                ApplyModelReview.ModelOutcome.LLM_ACCEPT,
                RelationType.CONTRIBUTES_TO,
                "FORWARD",
                "REPORTED",
                2,
                true,
                true,
                pair.source(),
                pair.target(),
                true,
                hex("dossier:" + pair.hypothesisId()),
                List.of(proof.evidenceId()),
                List.of(),
                List.of(proof.evidenceId()),
                List.of(),
                List.of(),
                List.of(),
                List.of(proof),
                UUID.randomUUID());
    }

    private String authorityTrail(Pair pair) {
        return jdbc.sql("""
                SELECT string_agg(outcome || ':' || authority, ',' ORDER BY decision_version)
                FROM causal_decisions WHERE hypothesis_id = :id
                """)
                .param("id", pair.hypothesisId())
                .query(String.class)
                .single();
    }

    private record Pair(UUID source, UUID target, UUID candidate, UUID hypothesisId) {}

    private Pair registeredPair() {
        return registeredPair(UUID.randomUUID(), UUID.randomUUID());
    }

    private Pair registeredPair(UUID source, UUID target) {
        var candidate = UUID.randomUUID();
        registerHypotheses.register(targetSet(target, 1, candidate, source));
        return new Pair(
                source,
                target,
                candidate,
                HypothesisIdentity.influence(source, target).hypothesisId());
    }

    private DecideCausalAssessment deciderWithDetails() {
        return new DecideCausalAssessment(
                decisionStore,
                analysisId -> Optional.ofNullable(details.get(analysisId)),
                decisionPublisher,
                validationTransactions,
                Instant::now,
                validationTelemetry);
    }

    /** Strict accept detail of a generation; {@code change} overrides conclusion, type, reasons and ids. */
    private AssessmentDetail detail(Pair pair, long generation, Consumer<Map<String, Object>> change) {
        var values = new HashMap<String, Object>();
        values.put("conclusion", "SUPPORTED");
        values.put("type", "CONTRIBUTES_TO");
        values.put("reasons", List.of("MECHANISM_GROUNDED"));
        values.put("analysis", UUID.randomUUID());
        values.put("hypothesis", pair.hypothesisId());
        values.put("candidate", pair.candidate());
        values.put("register", true);
        values.put("sourceFacts", hex("fs"));
        values.put("temporalIncompatible", false);
        values.put("run", UUID.nameUUIDFromBytes(("run" + pair.target() + generation).getBytes()));
        change.accept(values);
        var candidate = (UUID) values.get("candidate");
        if ((boolean) values.get("register")) {
            registerHypotheses.register(targetSet(pair.target(), generation, candidate, pair.source()));
        }
        var evidence = hex("evidence" + pair.source());
        var start = Instant.parse("2026-01-10T00:00:00Z");
        @SuppressWarnings("unchecked")
        var reasons = (List<String>) values.get("reasons");
        var temporalIncompatible = (boolean) values.get("temporalIncompatible");
        var sourceStart = temporalIncompatible ? start.plusSeconds(1_036_800) : start;
        var supported = "SUPPORTED".equals(values.get("conclusion")) || "UNDETERMINED".equals(values.get("conclusion"));
        var detail = new AssessmentDetail(
                2,
                (UUID) values.get("analysis"),
                (UUID) values.get("hypothesis"),
                "INFLUENCE",
                candidate,
                1,
                hex("eval" + candidate),
                (UUID) values.get("run"),
                generation,
                pair.source(),
                pair.target(),
                new AssessmentDetail.EventSnapshot(
                        pair.source(),
                        1,
                        (String) values.get("sourceFacts"),
                        "STRIKE",
                        sourceStart,
                        sourceStart.plusSeconds(86_400),
                        "DAY",
                        "OCCURRED",
                        1,
                        false),
                new AssessmentDetail.EventSnapshot(
                        pair.target(),
                        1,
                        hex("ft"),
                        "PRICE",
                        start.plusSeconds(864_000),
                        start.plusSeconds(950_400),
                        "DAY",
                        "OCCURRED",
                        1,
                        false),
                hex("input" + values.get("analysis")),
                hex("context"),
                temporalIncompatible
                        ? new AssessmentDetail.Temporal(
                                "AFTER",
                                "INCOMPATIBLE",
                                null,
                                List.of("SOURCE_STARTS_AFTER_TARGET"),
                                "causal-temporal-v1")
                        : new AssessmentDetail.Temporal(
                                "BEFORE",
                                "COMPATIBLE",
                                777_600L,
                                List.of("SOURCE_ENDS_BEFORE_TARGET"),
                                "causal-temporal-v1"),
                (String) values.get("type"),
                (String) values.get("conclusion"),
                reasons,
                0.6,
                supported
                        ? List.of(new AssessmentDetail.Step(
                                1, "s1", "SOURCE", "TARGET", "change", List.of(evidence), "SUPPORTED"))
                        : List.of(),
                supported
                        ? List.of(
                                new AssessmentDetail.Link(
                                        evidence,
                                        "EXPLICIT_CAUSAL_CLAIM",
                                        "SUPPORTS",
                                        "RELATION",
                                        "RELATION",
                                        "EXPLICIT",
                                        "STRONG"),
                                new AssessmentDetail.Link(
                                        evidence,
                                        "MECHANISM_STATEMENT",
                                        "SUPPORTS",
                                        "MECHANISM_STEP",
                                        "s1",
                                        "EXPLICIT",
                                        "STRONG"))
                        : List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(new AssessmentDetail.CatalogEvidence(
                        pair.source(),
                        evidence,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "AP",
                        evidence,
                        1,
                        false,
                        start,
                        "Statement")),
                "PASSED",
                Instant.now());
        details.put(detail.analysisId(), detail);
        return detail;
    }

    private static AssessmentNotification notify(AssessmentDetail detail) {
        return new AssessmentNotification(
                UUID.randomUUID(),
                2,
                detail.analysisId(),
                detail.hypothesisId(),
                detail.candidateId(),
                detail.candidateLifecycleVersion(),
                detail.evaluationFingerprint(),
                detail.runId(),
                detail.targetGeneration(),
                detail.sourceEventId(),
                detail.targetEventId(),
                detail.inputFingerprint(),
                detail.contextFingerprint(),
                UUID.randomUUID(),
                detail.analysisId());
    }

    private static AssessmentNotification copy(AssessmentNotification notification) {
        return new AssessmentNotification(
                UUID.randomUUID(),
                notification.schemaVersion(),
                notification.analysisId(),
                notification.hypothesisId(),
                notification.candidateId(),
                notification.candidateLifecycleVersion(),
                notification.evaluationFingerprint(),
                notification.runId(),
                notification.targetGeneration(),
                notification.sourceEventId(),
                notification.targetEventId(),
                notification.inputFingerprint(),
                notification.contextFingerprint(),
                notification.correlationId(),
                notification.causationId());
    }

    private ValidationTargetSet targetSet(UUID target, long generation, UUID candidate, UUID source) {
        var runId = UUID.nameUUIDFromBytes(("run" + target + generation).getBytes());
        return new ValidationTargetSet(
                UUID.randomUUID(),
                runId,
                generation,
                target,
                List.of(new ValidationTargetSet.Pair(candidate, source, 1, hex("eval" + candidate))),
                runId,
                runId);
    }

    private List<Map<String, Object>> registeredEvents(UUID target) {
        return jdbc.sql("""
                SELECT payload::text FROM outbox_events WHERE event_type = 'relation-hypothesis.registered'
                  AND payload->>'targetEventId' = :id ORDER BY created_at
                """).param("id", target.toString()).query(String.class).list().stream()
                .map(json -> objectMapper.readValue(json, Map.class))
                .map(map -> (Map<String, Object>) map)
                .toList();
    }

    /** What the causality consumer does with {@code relation-hypothesis.registered.v1}. */
    private void deliverBinding(Map<String, Object> payload) {
        causalityInput.binding(
                new HypothesisBinding(
                        UUID.fromString((String) payload.get("hypothesisId")),
                        UUID.fromString((String) payload.get("candidateId")),
                        ((Number) payload.get("candidateLifecycleVersion")).longValue(),
                        (String) payload.get("evaluationFingerprint"),
                        UUID.fromString((String) payload.get("runId")),
                        ((Number) payload.get("targetGeneration")).longValue(),
                        UUID.fromString((String) payload.get("sourceEventId")),
                        UUID.fromString((String) payload.get("targetEventId")),
                        (String) payload.get("relationFamily"),
                        (String) payload.get("discoveryFingerprint")),
                UUID.fromString((String) payload.get("messageId")));
    }

    /** What the validation consumer reads from {@code causal-assessment.completed.v2}. */
    private AssessmentNotification completedNotification(UUID groupId) {
        var json = jdbc.sql("""
                SELECT payload::text FROM outbox_events WHERE event_type = 'causal-assessment.completed'
                  AND (payload->>'targetGroupId')::uuid = :groupId
                """).param("groupId", groupId).query(String.class).single();
        var payload = objectMapper.readTree(json);
        return new AssessmentNotification(
                UUID.fromString(payload.get("messageId").asString()),
                payload.get("schemaVersion").asInt(),
                UUID.fromString(payload.get("analysisId").asString()),
                UUID.fromString(payload.get("hypothesisId").asString()),
                UUID.fromString(payload.get("candidateId").asString()),
                payload.get("lifecycleVersion").asLong(),
                payload.get("evaluationFingerprint").asString(),
                UUID.fromString(payload.get("runId").asString()),
                payload.get("targetGeneration").asLong(),
                UUID.fromString(payload.get("sourceEventId").asString()),
                UUID.fromString(payload.get("targetEventId").asString()),
                payload.get("inputFingerprint").asString(),
                payload.get("contextFingerprint").asString(),
                UUID.fromString(payload.get("correlationId").asString()),
                UUID.fromString(payload.get("causationId").asString()));
    }

    private List<String> outboxTypes(UUID hypothesisId) {
        return jdbc.sql("SELECT event_type FROM outbox_events WHERE partition_key = :id")
                .param("id", hypothesisId.toString())
                .query(String.class)
                .list();
    }

    private ApplyModelReview applyModelReview(boolean shadowMode) {
        return new ApplyModelReview(
                decisionStore, decisionPublisher, validationTransactions, Instant::now, shadowMode, modelReviewAudit);
    }

    private UUID latestDecisionId(Pair pair) {
        return jdbc.sql(
                        "SELECT decision_id FROM causal_decisions WHERE hypothesis_id = :id ORDER BY decision_version DESC LIMIT 1")
                .param("id", pair.hypothesisId())
                .query(UUID.class)
                .single();
    }

    private String latestDecisionReason(Pair pair) {
        return jdbc.sql("""
                SELECT reason_codes::text FROM causal_decisions
                WHERE hypothesis_id = :id ORDER BY decision_version DESC LIMIT 1
                """)
                .param("id", pair.hypothesisId())
                .query(String.class)
                .single();
    }

    private String applicationOutcome(CausalModelReview review) {
        return jdbc.sql("SELECT outcome FROM causal_model_review_applications WHERE review_id = :id")
                .param("id", review.reviewId())
                .query(String.class)
                .single();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> applicationRuntimeManifest(CausalModelReview review) {
        var value =
                jdbc.sql("""
                SELECT runtime_manifest::text FROM causal_model_review_applications WHERE review_id = :id
                """).param("id", review.reviewId()).query(String.class).single();
        return objectMapper.readValue(value, Map.class);
    }

    private String applicationRuntimeFingerprint(CausalModelReview review) {
        return jdbc.sql("""
                SELECT runtime_manifest_fingerprint FROM causal_model_review_applications WHERE review_id = :id
                """).param("id", review.reviewId()).query(String.class).single();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> decisionRuntimeManifest(UUID decisionId) {
        var value = jdbc.sql("SELECT runtime_manifest::text FROM causal_decisions WHERE decision_id = :id")
                .param("id", decisionId)
                .query(String.class)
                .single();
        return objectMapper.readValue(value, Map.class);
    }

    private String decisionRuntimeFingerprint(UUID decisionId) {
        return jdbc.sql("SELECT runtime_manifest_fingerprint FROM causal_decisions WHERE decision_id = :id")
                .param("id", decisionId)
                .query(String.class)
                .single();
    }

    /** Persisted Terra review; the application audit and decision reference it by foreign key. */
    private CausalModelReview modelReview(Pair pair, CausalModelReviewOutcome outcome, String fingerprintSeed) {
        var accept = outcome == CausalModelReviewOutcome.LLM_ACCEPT;
        var review = new CausalModelReview(
                UUID.randomUUID(),
                pair.hypothesisId(),
                pair.candidate(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "terra-model",
                "adjudication-v3",
                "causal-model-review-v3",
                (fingerprintSeed + "0".repeat(64)).substring(0, 64),
                outcome,
                accept ? CausalModelRelationType.CONTRIBUTES_TO : null,
                0.8,
                List.of("TEMPORAL_INDETERMINATE"),
                List.of(accept ? "SUPPORTED" : "CORRELATION_ONLY"),
                List.of(),
                List.of("evidence-1"),
                "COMPATIBLE",
                "FULLY_GROUNDED",
                "LOWER",
                "Auditable verdict.",
                Instant.now());
        modelReviews.record(review);
        return review;
    }

    private static ApplyModelReview.Input modelInput(
            CausalModelReview review, UUID priorDecisionId, Pair pair, ApplyModelReview.ModelOutcome outcome) {
        return new ApplyModelReview.Input(
                review.reviewId(),
                priorDecisionId,
                pair.hypothesisId(),
                outcome,
                outcome == ApplyModelReview.ModelOutcome.LLM_ACCEPT ? RelationType.CONTRIBUTES_TO : null,
                0.8,
                UUID.randomUUID());
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    private UUID event(int day, String publisher, String statement) {
        var id = UUID.randomUUID();
        var start = Instant.parse("2026-01-01T00:00:00Z").plus(Duration.ofDays(day));
        var item = new EvidenceItem(
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                publisher,
                Instant.parse("2026-10-01T00:00:00Z"),
                "en",
                statement,
                hex("prov" + id),
                null,
                new EvidenceItem.Provenance(hex("content" + id), 0, statement.length(), hex(statement)));
        contexts.put(
                new EventVersionKey(id, 1, 1),
                new EventContext(
                        EventContext.Status.FOUND,
                        new EventFacts(
                                id,
                                1,
                                hex("facts" + id),
                                "ACQUISITION",
                                new EventTime(
                                        start,
                                        start.plus(Duration.ofDays(1)),
                                        EventTime.Granularity.DAY,
                                        EventTime.Lifecycle.OCCURRED),
                                List.of()),
                        new EvidenceSet(1, 1, hex("set" + id), false, List.of(item))));
        return id;
    }

    private AnalyzeCausalBatch analyze() {
        var estimator = new CharacterTokenEstimator("it-estimator", 8_000, 0.15, 700);
        var assembler = new BatchAssembler(analysisSettings, estimator);
        RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer = new RelationAnalyzer<>() {
            @Override
            public AnalyzerDescriptor descriptor() {
                return new AnalyzerDescriptor(
                        "fake-llm", "it-v2", Map.of("promptVersion", "p2", "schemaVersion", "s2"));
            }

            @Override
            public AnalysisBatchOutput analyze(AnalysisBatchInput input) {
                var groups = input.groups().stream()
                        .map(group -> new AnalysisBatchOutput.OutputGroup(
                                group.ref(),
                                group.pairs().stream()
                                        .map(pair -> new AnalysisBatchOutput.OutputPair(
                                                pair.ref(),
                                                CausalAnalysisPersistenceIT.supported(input.evidence().stream()
                                                        .filter(item ->
                                                                item.eventRef().equals(pair.sourceEventRef()))
                                                        .findFirst()
                                                        .orElseThrow()
                                                        .ref())))
                                        .toList(),
                                group.pairs().stream()
                                        .map(AnalysisBatchInput.InputPair::ref)
                                        .toList(),
                                List.of(),
                                List.of(),
                                List.of()))
                        .toList();
                return new AnalysisBatchOutput(
                        groups,
                        List.of(),
                        new ProviderCall(
                                "fake",
                                "fake-model",
                                input.route(),
                                100,
                                50,
                                10L,
                                5,
                                "stop",
                                hex("request"),
                                hex("response"),
                                false,
                                "{}"));
            }
        };
        CausalAnalysisContextProvider provider = new CausalAnalysisContextProvider() {
            @Override
            public boolean historyReady() {
                return true;
            }

            @Override
            public Map<EventVersionKey, EventContext> load(Collection<EventVersionKey> keys) {
                var result = new LinkedHashMap<EventVersionKey, EventContext>();
                keys.forEach(key -> result.put(
                        key, contexts.getOrDefault(key, EventContext.of(EventContext.Status.HISTORY_MISSING))));
                return result;
            }
        };
        var planner = new GroupPlanner(
                analysisSettings,
                new TemporalRelationAnalyzer("causal-temporal-v1"),
                assembler,
                analyzer.descriptor().canonical());
        return new AnalyzeCausalBatch(
                analysisSettings,
                causalityStore,
                provider,
                analyzer,
                estimator,
                causalityPublisher,
                causalityTransactions,
                () -> Instant.now().plus(Duration.ofMinutes(1)),
                causalityTelemetry,
                planner,
                assembler);
    }

    private static String hex(String value) {
        return CausalFingerprint.sha256(value);
    }
}
