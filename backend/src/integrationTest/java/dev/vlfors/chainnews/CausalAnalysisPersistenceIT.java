package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisBatchOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalysisSettings;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzeCausalBatch;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchCommit;
import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzerDescriptor;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchAssembler;
import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.CharacterTokenEstimator;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventContext;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupPlanner;
import dev.vlfors.chainnews.causality.internal.application.analysis.HypothesisBinding;
import dev.vlfors.chainnews.causality.internal.application.analysis.LifecycleChange;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.application.analysis.RedriveFailedCausalGroups;
import dev.vlfors.chainnews.causality.internal.application.analysis.RegisterCandidateInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.causality.internal.application.port.AnalysisBatchCapacity;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisSpendReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAssessmentPublisher;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchSummary;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.causality.internal.application.temporal.TemporalRelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;
import dev.vlfors.chainnews.causality.internal.domain.EventFacts;
import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceLink;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceSet;
import dev.vlfors.chainnews.causality.internal.domain.GroupPair;
import dev.vlfors.chainnews.causality.internal.domain.MechanismStep;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;
import dev.vlfors.chainnews.validation.internal.application.decision.CausalDecisionPolicy;
import dev.vlfors.chainnews.validation.internal.application.port.CausalAnalysisResultLookup;
import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalAnalysisPersistenceIT {
    private final RegisterCandidateInput register;
    private final CausalAnalysisStore store;
    private final CausalAssessmentPublisher publisher;
    private final CausalityTransactions transactions;
    private final CausalityTelemetry telemetry;
    private final AnalysisSettings settings;
    private final JdbcClient jdbc;
    private final CausalAnalysisResultReader resultReader;

    private final Map<EventVersionKey, EventContext> contexts = new HashMap<>();
    private final Map<CausalAnalysisContextProvider.Pair, List<EvidenceItem>> claims = new HashMap<>();

    @Autowired
    private CausalAnalysisResultLookup validationResults;

    @Autowired
    private RedriveFailedCausalGroups redriveFailedGroups;

    @Autowired
    private CausalAnalysisSpendReader spendReader;

    @Autowired
    private CandidateEventFactsStore candidateFacts;

    private final List<AnalysisBatchInput> calls = new ArrayList<>();
    private Function<AnalysisBatchInput, AnalysisBatchOutput> responder = CausalAnalysisPersistenceIT::plausibleForAll;
    private Consumer<AnalysisBatchInput> duringCall = input -> {};
    private boolean dossierCurrentAfterCall = true;
    private boolean dossierCurrentAtCommit = true;

    @Autowired
    CausalAnalysisPersistenceIT(
            RegisterCandidateInput register,
            CausalAnalysisStore store,
            CausalAssessmentPublisher publisher,
            CausalityTransactions transactions,
            CausalityTelemetry telemetry,
            AnalysisSettings settings,
            JdbcClient jdbc,
            CausalAnalysisResultReader resultReader) {
        this.register = register;
        this.store = store;
        this.publisher = publisher;
        this.transactions = transactions;
        this.telemetry = telemetry;
        this.settings = settings;
        this.jdbc = jdbc;
        this.resultReader = resultReader;
    }

    @BeforeEach
    void isolateFromOtherWork() {
        dossierCurrentAfterCall = true;
        dossierCurrentAtCommit = true;
        jdbc.sql("""
                UPDATE causal_target_groups SET status = 'COMPLETED', claimed_until = NULL
                WHERE status IN ('READY', 'CLAIMED')
                """).update();
    }

    @AfterEach
    void resetBenchmarkFence() {
        BenchmarkDispatchFence.reset();
    }

    @Test
    void dossierMutationAfterTheFirstFreshnessCheckCannotCommitTheResult() {
        var group = manifest(target(145), 1, source(135));
        dossierCurrentAtCommit = false;

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_FAILED);

        assertThat(resultCount(group, "PASSED")).isZero();
        assertThat(completions(group)).isZero();
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_analysis_attempts
                WHERE error_code = 'STALE_DOSSIER'
                """).query(Long.class).single()).isPositive();
    }

    @Test
    void lunaSpendReaderSumsStoredAttemptTokensInsideTheWindow() {
        manifest(target(140), 1, source(130));
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        var expected = jdbc.sql("""
                SELECT coalesce(sum(input_tokens), 0) || '/' || coalesce(sum(output_tokens), 0)
                FROM causal_analysis_attempts
                """).query(String.class).single();

        var all = spendReader.analysisTokensSince(Instant.parse("2000-01-01T00:00:00Z"));
        var future = spendReader.analysisTokensSince(Instant.now().plusSeconds(86_400));

        assertThat(all.inputTokens() + "/" + all.outputTokens()).isEqualTo(expected);
        assertThat(future).isEqualTo(new CausalAnalysisSpendReader.AnalysisTokens(0, 0));
    }

    @Test
    void threeTargetsWithSharedSourcesAreSplitAtTheSafePairLimitAndDeduplicateEachCatalog() {
        var a = source(10);
        var b = source(11);
        var c = source(12);
        var d = source(13);
        var t1 = manifest(target(100), 1, a, b, c);
        var t2 = manifest(target(100), 1, a, b, d);
        var t3 = manifest(target(100), 1, a, c, d);

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        assertThat(calls).hasSize(2);
        assertThat(calls.get(0)).satisfies(input -> {
            assertThat(input.groups()).hasSize(2);
            assertThat(input.events()).hasSize(6);
            assertThat(input.evidence()).hasSize(6);
        });
        assertThat(calls.get(1)).satisfies(input -> {
            assertThat(input.groups()).hasSize(1);
            assertThat(input.events()).hasSize(4);
            assertThat(input.evidence()).hasSize(4);
        });
        for (var group : List.of(t1, t2, t3)) {
            assertThat(resultCount(group, "PASSED")).isEqualTo(3);
            assertThat(completions(group)).isEqualTo(3);
        }
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events WHERE event_type = 'causal-assessment.completed'
                  AND payload->>'targetEventId' = :targetId AND payload->>'trusted' = 'false'
                """)
                        .param("targetId", t1.targetEventId().toString())
                        .query(Long.class)
                        .single())
                .isEqualTo(3);
        assertThat(jdbc.sql("""
                SELECT payload->>'status' FROM outbox_events WHERE event_type = 'causal-analysis.batch-completed'
                  AND (payload->>'batchId')::uuid = (SELECT batch_id FROM causal_analysis_results
                                                     WHERE group_id = :groupId LIMIT 1)
                """)
                        .param("groupId", t1.groupId())
                        .query(String.class)
                        .single())
                .isEqualTo("COMPLETED");
    }

    @Test
    void quotaAdmissionRunsTheOverflowChunkWholeAndBlocksTheFollowingChunk() {
        var large = manifest(target(100), 1, source(10), source(11));
        var small = manifest(target(101), 1, source(12));
        AnalysisBatchCapacity capacity = chunks -> {
            var admitted = chunks.stream()
                    .filter(chunk -> chunk.pairWork().size() > 1)
                    .map(AnalysisBatchCapacity.Chunk::key)
                    .collect(Collectors.toSet());
            var deferred = chunks.stream()
                    .filter(chunk -> chunk.pairWork().size() == 1)
                    .collect(Collectors.toMap(AnalysisBatchCapacity.Chunk::key, chunk -> "SEARCH_UNIQUE_PAIR_LIMIT"));
            return new AnalysisBatchCapacity.Selection(admitted, deferred);
        };

        assertThat(analyze(capacity).runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        assertThat(calls).singleElement().satisfies(input -> {
            assertThat(input.groups()).hasSize(1);
            assertThat(input.groups().getFirst().pairs()).hasSize(2);
        });
        assertThat(resultCount(large, "PASSED")).isEqualTo(2);
        assertThat(groupStatus(large)).isEqualTo("COMPLETED");
        assertThat(resultCount(small, "PASSED")).isZero();
        assertThat(groupStatus(small)).isEqualTo("BUDGET_BLOCKED");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_group_pairs
                WHERE group_id=:groupId AND status='BUDGET_BLOCKED'
                """)
                        .param("groupId", small.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void pairWithoutAPersistentHypothesisNeverReachesTheLlmUntilItsBindingArrives() {
        var targetId = target(100);
        var a = source(10);
        var b = source(11);
        var group = group(targetId, 1, List.of(a, b));
        register.manifest(group, GroupOrigin.ONLINE, UUID.randomUUID());

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
        assertThat(calls).isEmpty();

        var first = group.pairs().getFirst();
        register.binding(binding(group, first, hypothesisOf(group, first)), UUID.randomUUID());
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        assertThat(calls)
                .singleElement()
                .satisfies(
                        input -> assertThat(input.groups().getFirst().pairs()).hasSize(1));
        assertThat(pairStatus(group, 2)).isEqualTo("PENDING:0");
        assertThat(groupStatus(group)).isEqualTo("READY");

        bind(group);
        analyze().runOnce();
        assertThat(resultCount(group, "PASSED")).isEqualTo(2);
        assertThat(groupStatus(group)).isEqualTo("COMPLETED");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events WHERE event_type = 'causal-assessment.completed'
                  AND topic = 'causal-assessment.completed.v2' AND schema_version = 2
                  AND (payload->>'targetGroupId')::uuid = :groupId AND jsonb_exists(payload, 'hypothesisId')
                  AND payload->>'assessmentConclusion' = 'SUPPORTED' AND NOT jsonb_exists(payload, 'rationale')
                """)
                        .param("groupId", group.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void bindingIsImmutableAndAnotherHypothesisForTheSameEvaluationIsAContractError() {
        var group = group(target(100), 1, List.of(source(10)));
        var pair = group.pairs().getFirst();
        var binding = binding(group, pair, hypothesisOf(group, pair));

        assertThat(register.binding(binding, UUID.randomUUID()))
                .isEqualTo(CausalAnalysisStore.BindingOutcome.REGISTERED);
        var laterRun = new HypothesisBinding(
                binding.hypothesisId(),
                pair.candidateId(),
                pair.lifecycleVersion(),
                pair.evaluationFingerprint(),
                UUID.randomUUID(),
                2,
                pair.sourceEventId(),
                group.targetEventId(),
                "INFLUENCE",
                hex("other discovery"));
        assertThat(register.binding(laterRun, UUID.randomUUID()))
                .isEqualTo(CausalAnalysisStore.BindingOutcome.DUPLICATE);
        assertThat(jdbc.sql("SELECT target_generation FROM causal_hypothesis_bindings WHERE candidate_id = :id")
                        .param("id", pair.candidateId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThatThrownBy(() -> register.binding(binding(group, pair, UUID.randomUUID()), UUID.randomUUID()))
                .isInstanceOf(CausalityContractException.class);
    }

    @Test
    void publicReaderServesTheExactImmutableDetailWithItsEvidenceCatalog() {
        var group = manifest(target(100), 1, source(10));
        analyze().runOnce();
        var analysisId = jdbc.sql("SELECT analysis_id FROM causal_analysis_results WHERE group_id = :groupId")
                .param("groupId", group.groupId())
                .query(UUID.class)
                .single();

        var detail = resultReader.findByAnalysisId(analysisId).orElseThrow();

        var pair = group.pairs().getFirst();
        assertThat(detail.contractVersion()).isEqualTo(2);
        assertThat(detail.hypothesisId()).isEqualTo(hypothesisOf(group, pair));
        assertThat(detail.recommendedRelationType()).isEqualTo("CONTRIBUTES_TO");
        assertThat(detail.source().eventId()).isEqualTo(pair.sourceEventId());
        assertThat(detail.source().granularity()).isEqualTo("DAY");
        assertThat(detail.evidenceCatalog()).hasSize(2).allSatisfy(item -> {
            assertThat(item.eventId()).isIn(pair.sourceEventId(), group.targetEventId());
            assertThat(item.provenanceFingerprint()).isEqualTo(item.evidenceId());
            assertThat(item.statement()).startsWith("Statement");
        });
        assertThat(detail.evidenceLinks())
                .extracting(CausalAnalysisDetail.EvidenceLink::targetRef)
                .containsExactlyInAnyOrder("RELATION", "s1");
        assertThat(detail.mechanismChain().getFirst().evidenceIds())
                .containsExactly(detail.evidenceLinks().getFirst().evidenceId());
        assertThat(resultReader.findByAnalysisId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void explicitArticleClaimReachesTheModelAndItsDetailIsAcceptedByValidation() {
        var sourceId = source(10);
        var targetId = target(100);
        var claimId = UUID.randomUUID();
        var quote = "The deal triggered the rally.";
        var claim = new EvidenceItem(
                sourceId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "coindesk",
                Instant.parse("2026-10-02T00:00:00Z"),
                "en",
                quote,
                hex("claim" + claimId),
                new EvidenceItem.Claim(
                        claimId, sourceId, targetId, "EXPLICIT", "triggered", "AUTHOR", null, false, null),
                provenance(quote));
        claims.put(new CausalAnalysisContextProvider.Pair(sourceId, targetId), List.of(claim));
        responder = input -> new AnalysisBatchOutput(
                input.groups().stream()
                        .map(group -> new AnalysisBatchOutput.OutputGroup(
                                group.ref(),
                                group.pairs().stream()
                                        .map(pair -> new AnalysisBatchOutput.OutputPair(
                                                pair.ref(),
                                                supported(input.evidence().stream()
                                                        .filter(AnalysisBatchInput.CatalogEvidence::relationClaim)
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
                        .toList(),
                List.of(),
                plausibleForAll(input).call());
        var group = group(targetId, 1, List.of(sourceId), false);
        var pair = group.pairs().getFirst();
        var hypothesis = HypothesisIdentity.influence(sourceId, targetId);
        register.manifest(group, GroupOrigin.ONLINE, UUID.randomUUID());
        register.binding(binding(group, pair, hypothesis.hypothesisId()), UUID.randomUUID());

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        assertThat(calls.getLast().evidence())
                .filteredOn(AnalysisBatchInput.CatalogEvidence::relationClaim)
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.causeEventRef())
                            .isEqualTo(calls.getLast()
                                    .groups()
                                    .getFirst()
                                    .pairs()
                                    .getFirst()
                                    .sourceEventRef());
                    assertThat(item.effectEventRef())
                            .isEqualTo(calls.getLast().groups().getFirst().targetEventRef());
                    assertThat(item.statement()).isEqualTo("The deal triggered the rally.");
                });
        var analysisId = jdbc.sql("SELECT analysis_id FROM causal_analysis_results WHERE group_id = :groupId")
                .param("groupId", group.groupId())
                .query(UUID.class)
                .single();
        assertThat(resultReader.findByAnalysisId(analysisId).orElseThrow().evidenceCatalog())
                .filteredOn(item -> "RELATION_CLAIM".equals(item.kind()))
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.claimId()).isEqualTo(claimId);
                    assertThat(item.causeEventId()).isEqualTo(sourceId);
                    assertThat(item.effectEventId()).isEqualTo(targetId);
                    assertThat(item.claimKind()).isEqualTo("EXPLICIT");
                });

        // Validation reads the same detail through its own port and accepts on the claim alone.
        var detail = validationResults.find(analysisId).orElseThrow();
        var report = new AssessmentVerifier()
                .verify(
                        new RelationHypothesis(
                                hypothesis.hypothesisId(),
                                hypothesis,
                                HypothesisStatus.ACTIVE,
                                1,
                                null,
                                0,
                                0,
                                Instant.now(),
                                Instant.now()),
                        detail);
        assertThat(report.evidenceRefs())
                .anySatisfy(ref -> assertThat(ref.explicitRelationClaim()).isTrue());
        assertThat(new CausalDecisionPolicy().decide(report).outcome()).isEqualTo(DecisionOutcome.ACCEPT);
    }

    @Test
    void incompatibleTimeAndMissingEvidenceAreRecordedWithoutCallingTheModel() {
        var after = source(150);
        var ungrounded = source(20, List.of());
        var group = manifest(target(100), 1, after, ungrounded);

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.COMPLETED_WITHOUT_LLM);

        assertThat(calls).isEmpty();
        assertThat(jdbc.sql("""
                SELECT string_agg(conclusion || '/' || temporal_plausibility || '/' ||
                    (result #>> '{assessment,reasonCodes,0}'), ',' ORDER BY conclusion)
                FROM causal_analysis_results WHERE group_id = :groupId
                """)
                        .param("groupId", group.groupId())
                        .query(String.class)
                        .single())
                .isEqualTo("NOT_SUPPORTED/INCOMPATIBLE/TEMPORAL_INCOMPATIBLE,"
                        + "UNDETERMINED/COMPATIBLE/MISSING_GROUNDED_CONTEXT");
        assertThat(resultCount(group, "DETERMINISTIC")).isEqualTo(2);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_analysis_results
                WHERE group_id = :groupId AND contract_version = 2 AND hypothesis_id IS NOT NULL
                """)
                        .param("groupId", group.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void staleSourceFactsCloseWithoutAnLlmAndDirtyTheTargetOnce() {
        assertStaleClosesWithoutAnLlm(false);
    }

    @Test
    void staleTargetFactsCloseWithoutAnLlmAndDirtyTheTargetOnce() {
        assertStaleClosesWithoutAnLlm(true);
    }

    private void assertStaleClosesWithoutAnLlm(boolean targetStale) {
        var targetId = target(100);
        candidateFacts.apply(
                UUID.randomUUID(),
                new CandidateEventFacts(
                        targetId,
                        1,
                        1,
                        1,
                        CandidateEventType.MARKET_MOVEMENT,
                        Instant.parse("2026-02-01T00:00:00Z"),
                        Instant.parse("2026-02-02T00:00:00Z"),
                        CandidateEventFacts.TimeGranularity.DAY,
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                        CandidateEventFacts.IdentityStatus.CONFIRMED,
                        List.of()));
        jdbc.sql("UPDATE candidate_target_state SET processed_revision = dirty_revision WHERE target_event_id = :id")
                .param("id", targetId)
                .update();
        var before = jdbc.sql("SELECT dirty_revision FROM candidate_target_state WHERE target_event_id = :id")
                .param("id", targetId)
                .query(Long.class)
                .single();
        var callsBefore = calls.size();
        UUID sourceId;
        if (targetStale) {
            contexts.put(new EventVersionKey(targetId, 1, 1), EventContext.of(EventContext.Status.STALE));
            sourceId = source(10);
        } else {
            sourceId = UUID.randomUUID();
            contexts.put(new EventVersionKey(sourceId, 1, 1), EventContext.of(EventContext.Status.STALE));
        }
        var group = manifest(targetId, 1, sourceId);

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.COMPLETED_WITHOUT_LLM);
        assertThat(calls).hasSize(callsBefore);
        assertThat(pairStatus(group, 1)).startsWith("STALE");
        assertThat(jdbc.sql("SELECT last_error_code FROM causal_group_pairs WHERE group_id = :groupId")
                        .param("groupId", group.groupId())
                        .query(String.class)
                        .single())
                .isEqualTo("STALE_CONTEXT");
        var after = jdbc.sql("SELECT dirty_revision FROM candidate_target_state WHERE target_event_id = :id")
                .param("id", targetId)
                .query(Long.class)
                .single();
        assertThat(after).isEqualTo(before + 1);
        assertThat(jdbc.sql("SELECT outcome FROM candidate_target_refresh_requests WHERE group_id = :groupId")
                        .param("groupId", group.groupId())
                        .query(String.class)
                        .single())
                .isEqualTo("REQUESTED");

        transactions.run(() -> store.commit(
                new BatchCommit(
                        null,
                        "COMPLETED",
                        1,
                        List.of(new BatchCommit.GroupCommit(
                                group.groupId(),
                                group.targetEventId(),
                                group.targetGeneration(),
                                List.of(),
                                Map.of(group.pairs().get(0).candidateId(), "STALE_CONTEXT"),
                                Map.of(),
                                Map.of(),
                                null,
                                null,
                                null))),
                Instant.now()));
        assertThat(jdbc.sql("SELECT dirty_revision FROM candidate_target_state WHERE target_event_id = :id")
                        .param("id", targetId)
                        .query(Long.class)
                        .single())
                .isEqualTo(after);
        assertThat(jdbc.sql("SELECT count(*) FROM candidate_target_refresh_requests WHERE group_id = :groupId")
                        .param("groupId", group.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void competingWorkerCannotClaimAGroupWhoseCallIsInFlight() throws Exception {
        var group = manifest(target(100), 1, source(10), source(11));
        var inCall = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        duringCall = input -> {
            inCall.countDown();
            try {
                finish.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> analyze().runOnce());
            assertThat(inCall.await(20, TimeUnit.SECONDS)).isTrue();
            duringCall = input -> {};

            assertThat(analyze().runOnce()).as("lease holds the group").isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
            finish.countDown();
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        }

        assertThat(calls).as("one paid call for the group").hasSize(1);
        assertThat(resultCount(group, "PASSED")).isEqualTo(2);
        assertThat(completions(group)).isEqualTo(2);
    }

    @Test
    void crashDuringTheCallLeavesOnlyALeaseAndTheNextWorkerCompletesOnce() {
        var group = manifest(target(100), 1, source(10), source(11));
        duringCall = input -> {
            throw new Crash();
        };
        assertThatThrownBy(() -> analyze().runOnce()).isInstanceOf(Crash.class);
        assertThat(groupStatus(group)).isEqualTo("CLAIMED");
        assertThat(resultCount(group, "PASSED")).isZero();

        duringCall = input -> {};
        assertThat(analyze().runOnce()).as("lease not expired yet").isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
        assertThat(analyze(Duration.ofHours(1), publisher).runOnce())
                .isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        assertThat(groupStatus(group)).isEqualTo("COMPLETED");
        assertThat(resultCount(group, "PASSED")).isEqualTo(2);
        assertThat(completions(group)).as("no duplicate notification").isEqualTo(2);
    }

    @Test
    void crashInsideTheCommitRollsBackResultsAndOutboxTogether() {
        var group = manifest(target(100), 1, source(10), source(11));
        var crashing = new CausalAssessmentPublisher() {
            @Override
            public void completed(AnalysisResult result) {
                publisher.completed(result);
                throw new Crash();
            }

            @Override
            public void batchCompleted(BatchSummary summary) {
                publisher.batchCompleted(summary);
            }
        };
        assertThatThrownBy(() -> analyze(Duration.ofMinutes(1), crashing).runOnce())
                .isInstanceOf(Crash.class);
        assertThat(resultCount(group, "PASSED")).as("result rows rolled back").isZero();
        assertThat(completions(group)).as("outbox rows rolled back").isZero();

        assertThat(analyze(Duration.ofHours(1), publisher).runOnce())
                .isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        assertThat(resultCount(group, "PASSED")).isEqualTo(2);
        assertThat(completions(group)).isEqualTo(2);
    }

    /** Simulated process death: not a RuntimeException, so no provider-failure handler can catch it. */
    private static final class Crash extends Error {
        Crash() {
            super("simulated worker crash", null, false, false);
        }
    }

    @Test
    void operatorRedriveRequeuesAFailedGroupWhichThenCompletesAndIsIdempotent() {
        var group = manifest(target(100), 1, source(10), source(11));
        // The worker's terminal path: provider attempts exhausted.
        store.release(group.groupId(), Instant.now(), "PROVIDER_FAILED", true, 1);
        assertThat(groupStatus(group)).isEqualTo("FAILED");
        assertThat(pairStatus(group, 1)).isEqualTo("FAILED:0");
        assertThat(BenchmarkTechnicalCompletion.read(jdbc))
                .containsEntry("currentFailedGroups", 1L)
                .containsEntry("currentFailedPairs", 2L)
                .extractingByKey("currentFailureCodes")
                .asList()
                .containsExactly("PROVIDER_FAILED=2");

        assertThat(redriveFailedGroups.redrive(group.groupId(), 10)).isEqualTo(1);
        assertThat(redriveFailedGroups.redrive(group.groupId(), 10))
                .as("idempotent")
                .isZero();
        assertThat(BenchmarkTechnicalCompletion.read(jdbc))
                .containsEntry("currentFailedGroups", 0L)
                .containsEntry("currentFailedPairs", 0L);
        assertThat(jdbc.sql("SELECT status || ':' || attempt_count || ':' || last_error_code FROM causal_target_groups "
                                + "WHERE group_id = :id")
                        .param("id", group.groupId())
                        .query(String.class)
                        .single())
                .isEqualTo("READY:0:OPERATOR_REDRIVE");
        assertThat(pairStatus(group, 1)).isEqualTo("PENDING:0");

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        assertThat(groupStatus(group)).isEqualTo("COMPLETED");
        assertThat(resultCount(group, "PASSED")).isEqualTo(2);
    }

    @Test
    void operatorRedriveNeverRevivesAFailedGroupSupersededByANewerGeneration() {
        var targetId = target(100);
        var old = manifest(targetId, 1, source(10));
        store.release(old.groupId(), Instant.now(), "PROVIDER_FAILED", true, 1);
        manifest(targetId, 2, source(11));

        assertThat(redriveFailedGroups.redrive(old.groupId(), 10)).isZero();
        assertThat(groupStatus(old)).isIn("FAILED", "SUPERSEDED");
    }

    @Test
    void partialResponseKeepsValidPairsAndReDrivesOnlyTheMissingOne() {
        var group = manifest(target(100), 1, source(10), source(11));
        responder = input -> withoutCandidate(
                plausibleForAll(input), input.groups().getFirst().pairs().get(1).ref());

        analyze().runOnce();
        assertThat(resultCount(group, "PASSED")).isEqualTo(1);
        assertThat(pairStatus(group, 2)).isEqualTo("PENDING:1");

        responder = CausalAnalysisPersistenceIT::plausibleForAll;
        analyze().runOnce();
        assertThat(calls.get(1).groups().getFirst().pairs()).hasSize(1);
        assertThat(resultCount(group, "PASSED")).isEqualTo(2);
        assertThat(groupStatus(group)).isEqualTo("COMPLETED");
    }

    @Test
    void exhaustedPairRedriveMarksTheGroupFailedAndRemainsVisibleIfGroupStatusIsCorrupt() {
        var group = manifest(target(151), 1, source(150));
        responder = input -> withoutCandidate(
                plausibleForAll(input),
                input.groups().getFirst().pairs().getFirst().ref());
        var pairKey = "candidate:" + group.pairs().getFirst().candidateId();
        BenchmarkDispatchFence.configure(new BenchmarkDispatchFence.Limits(10, 1, 10, 1, 0, 0, 100_000, 100_000, 2));
        BenchmarkDispatchFence.pausePaidAnalysis();
        BenchmarkDispatchFence.freezeAnalysisManifest(Map.of(pairKey, BenchmarkDispatchFence.PairChannel.SEARCH));
        BenchmarkDispatchFence.openPaidAnalysis();
        BenchmarkDispatchFence.admitAnalysis(Map.of(pairKey, BenchmarkDispatchFence.PairChannel.SEARCH));

        for (int attempt = 0; attempt <= settings.pairRedriveAttempts(); attempt++) {
            assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        }

        assertThat(groupStatus(group)).isEqualTo("FAILED");
        assertThat(pairStatus(group, 1)).isEqualTo("FAILED:" + (settings.pairRedriveAttempts() + 1));
        assertThat(BenchmarkDispatchFence.snapshot().reservedReviewCalls()).isZero();
        var failureCode = jdbc.sql("""
                SELECT last_error_code FROM causal_group_pairs WHERE group_id = :groupId AND rank = 1
                """)
                .param("groupId", group.groupId())
                .query(String.class)
                .single();
        assertThat(failureCode).startsWith("REDRIVE:").isNotEqualTo("REDRIVE");
        var technical = BenchmarkTechnicalCompletion.read(jdbc);
        assertThat(technical)
                .extractingByKey("currentFailedPairs")
                .asInstanceOf(InstanceOfAssertFactories.LONG)
                .isGreaterThanOrEqualTo(1L);
        assertThat(technical).extractingByKey("currentFailureCodes").asList().contains(failureCode + "=1");

        jdbc.sql("UPDATE causal_target_groups SET status = 'COMPLETED' WHERE group_id = :groupId")
                .param("groupId", group.groupId())
                .update();
        assertThat(BenchmarkTechnicalCompletion.read(jdbc))
                .extractingByKey("currentFailedPairs")
                .asInstanceOf(InstanceOfAssertFactories.LONG)
                .isGreaterThanOrEqualTo(1L);

        jdbc.sql("UPDATE causal_target_groups SET status = 'FAILED' WHERE group_id = :groupId")
                .param("groupId", group.groupId())
                .update();
        assertThat(redriveFailedGroups.redrive(group.groupId(), 10)).isEqualTo(1);
    }

    @Test
    void newerGenerationDuringTheCallKeepsTheResultButSuppressesItsCompletion() {
        var targetId = target(100);
        var a = source(10);
        var first = manifest(targetId, 1, a);
        duringCall = input -> manifest(targetId, 2, a);

        analyze().runOnce();

        assertThat(resultCount(first, "PASSED")).isEqualTo(1);
        assertThat(completions(first)).isZero();
        assertThat(groupStatus(first)).isEqualTo("SUPERSEDED");
    }

    /** REL-60: a new generation of a target that is still waiting keeps the time of its first unanalysed change. */
    @Test
    void newGenerationOfAWaitingTargetKeepsItsPendingSince() {
        var targetId = target(150);
        var first = manifest(targetId, 1, source(10));
        jdbc.sql(
                        "UPDATE causal_target_groups SET pending_since = pending_since - INTERVAL '7 minutes' WHERE group_id = :id")
                .param("id", first.groupId())
                .update();
        var second = manifest(targetId, 2, source(10), source(11));

        assertThat(jdbc.sql("""
                SELECT (SELECT status FROM causal_target_groups WHERE group_id = :first) || ':' ||
                       ((SELECT pending_since FROM causal_target_groups WHERE group_id = :second)
                        = (SELECT pending_since FROM causal_target_groups WHERE group_id = :first))
                """)
                        .param("first", first.groupId())
                        .param("second", second.groupId())
                        .query(String.class)
                        .single())
                .isEqualTo("SUPERSEDED:true");

        analyze().runOnce();
        var third = manifest(targetId, 3, source(10), source(11), source(12));
        assertThat(jdbc.sql("""
                SELECT (SELECT pending_since FROM causal_target_groups WHERE group_id = :third)
                       > (SELECT pending_since FROM causal_target_groups WHERE group_id = :second)
                """)
                        .param("second", second.groupId())
                        .param("third", third.groupId())
                        .query(Boolean.class)
                        .single())
                .as("after analysis the next change starts a new wait")
                .isTrue();
    }

    /** REL-114: a neighbour contributes bounded alternative evidence, so the old pair material changes. */
    @Test
    void analysisRecordsWhetherThePairOrOnlyItsGroupChanged() {
        var targetId = target(160);
        var a = source(10);
        manifest(targetId, 1, a);
        analyze().runOnce();
        manifest(targetId, 2, a, source(11));
        analyze().runOnce();

        assertThat(jdbc.sql("""
                SELECT string_agg(r.reanalysis_reason, ',' ORDER BY r.completed_at) FROM causal_analysis_results r
                WHERE r.target_event_id = :target AND r.source_event_id = :source
                """)
                        .param("target", targetId)
                        .param("source", a)
                        .query(String.class)
                        .single())
                .isEqualTo("NEW_PAIR,PAIR_CHANGED");
        assertThat(jdbc.sql("""
                SELECT count(DISTINCT pair_fingerprint) || ':' || count(DISTINCT group_input_fingerprint)
                FROM causal_analysis_results WHERE target_event_id = :target AND source_event_id = :source
                """)
                        .param("target", targetId)
                        .param("source", a)
                        .query(String.class)
                        .single())
                .as("bounded group evidence is pair material")
                .isEqualTo("2:2");
    }

    /** REL-114: pair reuse does not hide newly material bounded group evidence. */
    @Test
    void withPairReuseOnlyTheNewPairOfAChangedGroupGoesToTheModel() {
        var targetId = target(170);
        var a = source(10);
        manifest(targetId, 1, a);
        analyze().runOnce();
        assertThat(calls).hasSize(1);

        var b = source(11);
        manifest(targetId, 2, a, b);
        analyze(Duration.ofMinutes(1), publisher, settings.withPairAnalysisReuse(true))
                .runOnce();

        assertThat(calls).hasSize(2);
        assertThat(calls.getLast().groups().stream()
                        .mapToInt(group -> group.pairs().size())
                        .sum())
                .as("both pairs see the new material alternative")
                .isEqualTo(2);
        assertThat(jdbc.sql("""
                SELECT string_agg(source_event_id::text || ':' || reanalysis_reason, ',') FROM causal_analysis_results
                WHERE target_event_id = :target AND completed_at = (SELECT max(completed_at) FROM causal_analysis_results
                    WHERE target_event_id = :target AND source_event_id = :a)
                """)
                        .param("target", targetId)
                        .param("a", a)
                        .query(String.class)
                        .single())
                .isEqualTo(a + ":PAIR_CHANGED");
    }

    @Test
    void identicalGroupInputInANewRunAndLifecycleIsReusedWithoutTheLlm() {
        var targetId = target(100);
        var a = source(10);
        var first = manifest(targetId, 1, a);
        analyze().runOnce();
        assertThat(calls).hasSize(1);

        var pair = first.pairs().getFirst();
        var reselected = new TargetAnalysisGroup(
                null,
                targetId,
                UUID.randomUUID(),
                first.targetGeneration() + 1,
                first.selectedSetFingerprint(),
                1,
                1,
                List.of(new GroupPair(
                        pair.candidateId(),
                        3,
                        pair.evaluationFingerprint(),
                        pair.sourceEventId(),
                        1,
                        1,
                        1,
                        pair.impactExposure())),
                UUID.randomUUID(),
                UUID.randomUUID());
        register.manifest(reselected, GroupOrigin.ONLINE, UUID.randomUUID());
        bind(reselected);
        analyze().runOnce();

        assertThat(calls).hasSize(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_analysis_results
                WHERE group_id = :groupId AND reused_from_analysis_id IS NOT NULL
                """)
                        .param("groupId", reselected.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(completions(reselected)).isEqualTo(1);
    }

    @Test
    void identicalGroupInputInANewGenerationWithTheSameLifecycleGetsANewReusedResult() {
        var targetId = target(100);
        var sourceId = source(10);
        var first = manifest(targetId, 1, sourceId);
        analyze().runOnce();
        assertThat(calls).hasSize(1);

        var pair = first.pairs().getFirst();
        var rerun = new TargetAnalysisGroup(
                null,
                targetId,
                UUID.randomUUID(),
                first.targetGeneration() + 1,
                first.selectedSetFingerprint(),
                1,
                1,
                List.of(new GroupPair(
                        pair.candidateId(),
                        pair.lifecycleVersion(),
                        pair.evaluationFingerprint(),
                        pair.sourceEventId(),
                        1,
                        1,
                        1,
                        pair.impactExposure())),
                UUID.randomUUID(),
                UUID.randomUUID());
        register.manifest(rerun, GroupOrigin.ONLINE, UUID.randomUUID());
        bind(rerun);

        analyze().runOnce();

        assertThat(calls).hasSize(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_analysis_results
                WHERE group_id = :groupId AND reused_from_analysis_id IS NOT NULL
                """)
                        .param("groupId", rerun.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(completions(rerun)).isEqualTo(1);
    }

    @Test
    void failedQualityEscalatesOnlyThatGroupToPremiumWithoutAStandardResult() {
        var weak = manifest(target(100), 1, source(10));
        var strong = manifest(target(100), 1, source(11));
        responder = input -> {
            var output = plausibleForAll(input);
            var weakSource = input.evidence().stream()
                    .filter(item -> item.statement().equals("Statement 10"))
                    .findFirst()
                    .orElseThrow()
                    .eventRef();
            var weakRef = input.groups().stream()
                    .filter(group -> group.pairs().getFirst().sourceEventRef().equals(weakSource))
                    .findFirst()
                    .orElseThrow()
                    .ref();
            return hypotheticalFor(output, weakRef);
        };

        analyze().runOnce();
        assertThat(resultCount(strong, "PASSED")).isEqualTo(1);
        assertThat(resultCount(weak, "PASSED") + resultCount(weak, "DEGRADED")).isZero();
        assertThat(pairStatus(weak, 1)).isEqualTo("PENDING:0");

        responder = CausalAnalysisPersistenceIT::plausibleForAll;
        analyze().runOnce();
        assertThat(calls.get(1).route()).isEqualTo(ModelRoute.PREMIUM);
        assertThat(calls.get(1).groups()).hasSize(1);
        assertThat(calls.get(1).qualityHints()).isNotEmpty();
        assertThat(resultCount(weak, "PASSED")).isEqualTo(1);
    }

    @Test
    void repairedSchemaAloneKeepsGroundedStandardResult() {
        var group = manifest(target(100), 1, source(10));
        responder = input -> plausibleForAll(input, true);

        analyze().runOnce();

        assertThat(calls)
                .singleElement()
                .satisfies(call -> assertThat(call.route()).isEqualTo(ModelRoute.STANDARD));
        assertThat(resultCount(group, "PASSED")).isEqualTo(1);
    }

    @Test
    void qualityOfOnePairDoesNotDegradeItsNeighbourInTheSameChunk() {
        var group = manifest(target(100), 1, source(10), source(11));
        responder = input -> {
            var output = plausibleForAll(input);
            var grounded = output.groups().getFirst();
            var speculative =
                    hypotheticalFor(output, grounded.groupRef()).groups().getFirst();
            var mixed = new AnalysisBatchOutput.OutputGroup(
                    grounded.groupRef(),
                    List.of(speculative.pairs().getFirst(), grounded.pairs().getLast()),
                    grounded.comparativeOrder(),
                    List.of(),
                    List.of(),
                    List.of());
            return new AnalysisBatchOutput(List.of(mixed), List.of(), output.call());
        };

        analyze().runOnce();
        analyze().runOnce();

        assertThat(calls)
                .extracting(AnalysisBatchInput::route)
                .containsExactly(ModelRoute.STANDARD, ModelRoute.PREMIUM);
        assertThat(resultCount(group, "PASSED")).isEqualTo(1);
        assertThat(resultCount(group, "DEGRADED")).isEqualTo(1);
    }

    @Test
    void lifecycleOrderIsSemanticAndEqualVersionWithAnotherPayloadIsAContractError() {
        var candidate = UUID.randomUUID();
        var sourceId = UUID.randomUUID();
        var targetId = UUID.randomUUID();
        var selected = new LifecycleChange(LifecycleChange.Type.SELECTED, candidate, sourceId, targetId, 3, hex("new"));
        var invalidated =
                new LifecycleChange(LifecycleChange.Type.INVALIDATED, candidate, sourceId, targetId, 2, hex("old"));

        assertThat(register.lifecycle(selected, UUID.randomUUID()))
                .isEqualTo(CausalAnalysisStore.LifecycleOutcome.APPLIED);
        assertThat(register.lifecycle(invalidated, UUID.randomUUID()))
                .isEqualTo(CausalAnalysisStore.LifecycleOutcome.STALE);
        var forked = new LifecycleChange(LifecycleChange.Type.SELECTED, candidate, sourceId, targetId, 3, hex("fork"));
        assertThatThrownBy(() -> register.lifecycle(forked, UUID.randomUUID()))
                .isInstanceOf(CausalityContractException.class);
    }

    @Test
    void currentSelectedLegsExposeAStableTwoStepMechanismBridge() {
        var source = source(10);
        var intermediate = target(11);
        var target = target(12);
        var firstLeg = manifest(intermediate, 1, source);
        var secondLeg = manifest(target, 1, intermediate);
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));

        assertThat(store.findMechanismBridges(List.of(request))).singleElement().satisfies(bridge -> {
            assertThat(bridge.request()).isEqualTo(request);
            assertThat(bridge.intermediate()).isEqualTo(new EventVersionKey(intermediate, 1, 1));
            assertThat(bridge.firstCandidateId())
                    .isEqualTo(firstLeg.pairs().getFirst().candidateId());
            assertThat(bridge.secondCandidateId())
                    .isEqualTo(secondLeg.pairs().getFirst().candidateId());
            assertThat(bridge.retrievalRank()).isEqualTo(2);
        });
    }

    @Test
    void currentSelectedLegsExposeAStableThreeStepMechanismBridge() {
        var source = source(20);
        var firstIntermediate = target(21);
        var secondIntermediate = target(22);
        var target = target(23);
        var firstLeg = manifest(firstIntermediate, 1, source);
        var secondLeg = manifest(secondIntermediate, 1, firstIntermediate);
        var thirdLeg = manifest(target, 1, secondIntermediate);
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));

        assertThat(store.findMechanismBridges(List.of(request))).singleElement().satisfies(bridge -> {
            assertThat(bridge.intermediates())
                    .containsExactly(
                            new EventVersionKey(firstIntermediate, 1, 1),
                            new EventVersionKey(secondIntermediate, 1, 1));
            assertThat(bridge.candidateIds())
                    .containsExactly(
                            firstLeg.pairs().getFirst().candidateId(),
                            secondLeg.pairs().getFirst().candidateId(),
                            thirdLeg.pairs().getFirst().candidateId());
            assertThat(bridge.retrievalRank()).isEqualTo(3);
        });
    }

    @Test
    void runFinalAuditFindsAFourStepEvidencePathWhenIntermediateTypesAreUnknown() {
        var source = source(24);
        var firstIntermediate = target(25);
        var secondIntermediate = target(26);
        var thirdIntermediate = target(27);
        var target = target(28);
        saveCandidateFacts(source, 24);
        saveUnknownCandidateFacts(firstIntermediate, 25);
        saveUnknownCandidateFacts(secondIntermediate, 26);
        saveUnknownCandidateFacts(thirdIntermediate, 27);
        saveCandidateFacts(target, 28);
        var firstLeg = retainClaimLeg(source, firstIntermediate, "EXPLICIT");
        var secondLeg = retainClaimLeg(firstIntermediate, secondIntermediate, "EXPLICIT");
        var thirdLeg = retainClaimLeg(secondIntermediate, thirdIntermediate, "EXPLICIT");
        var fourthLeg = retainClaimLeg(thirdIntermediate, target, "EXPLICIT");
        var audit = CausalBenchmarkFinalPathAudit.load(jdbc);
        assertThat(audit.edgeCount()).isGreaterThanOrEqualTo(4);
        assertThat(audit.find(List.of(source.toString()), List.of(target.toString())))
                .satisfies(result -> {
                    assertThat(result.found()).isTrue();
                    assertThat(result.eventIds())
                            .containsExactly(source, firstIntermediate, secondIntermediate, thirdIntermediate, target);
                    assertThat(result.legs())
                            .extracting(leg -> leg.get("evidenceReference"))
                            .containsExactly(
                                    firstLeg.toString(),
                                    secondLeg.toString(),
                                    thirdLeg.toString(),
                                    fourthLeg.toString());
                    assertThat(result.hopCount()).isEqualTo(4);
                    assertThat(result.totalRank()).isEqualTo(4);
                    assertThat(result.confirmedLegCount()).isEqualTo(4);
                    assertThat(result.allLegsConfirmed()).isTrue();
                    assertThat(result.reviewRequiredLegs()).isEmpty();
                    assertThat(CausalBenchmarkFinalPathAudit.confirmed(
                                    result, Map.of("verdict", "ACCEPTED_LLM_SHADOW", "evidenceLevel", "SUPPORTED")))
                            .isTrue();
                    assertThat(CausalBenchmarkFinalPathAudit.confirmed(result, Map.of()))
                            .isTrue();
                });
    }

    @Test
    void runFinalAuditKeepsPendingPropositionsWithCanonicalUnknownEventsAsReviewableLegs() {
        var source = source(125);
        var intermediate = target(126);
        var target = target(127);
        saveCandidateFacts(source, 125);
        saveUnknownCandidateFacts(intermediate, 126);
        saveCandidateFacts(target, 127);
        retainPendingPropositionLeg(source, intermediate);
        retainPendingPropositionLeg(intermediate, target);

        var result =
                CausalBenchmarkFinalPathAudit.load(jdbc).find(List.of(source.toString()), List.of(target.toString()));

        assertThat(result.found()).isTrue();
        assertThat(result.eventIds()).containsExactly(source, intermediate, target);
        assertThat(result.reviewRequiredLegs()).hasSize(2);
        assertThat(result.legs())
                .allSatisfy(leg -> assertThat(leg)
                        .containsEntry("evidenceSource", "DISCOVERY")
                        .containsEntry("evidenceKind", "PENDING_PROPOSITION:PENDING_EFFECT_BINDING"));
    }

    @Test
    void runFinalAuditUsesCanonicalEventsAndDoesNotTreatMentionIdsAsGraphNodes() {
        var source = source(29);
        var intermediate = target(30);
        var target = target(31);
        saveCandidateFacts(source, 29);
        saveUnknownCandidateFacts(intermediate, 30);
        saveCandidateFacts(target, 31);
        retainClaimLeg(source, intermediate, "EXPLICIT");
        retainClaimLeg(intermediate, target, "EXPLICIT");

        var audit = CausalBenchmarkFinalPathAudit.load(jdbc);
        assertThat(audit.find(List.of("mention:" + source), List.of(target.toString()))
                        .found())
                .isFalse();
        assertThat(audit.find(List.of(source.toString()), List.of(target.toString()))
                        .found())
                .isTrue();
    }

    @Test
    void runFinalAuditKeepsDiscoveryOnlyLegsInOneReviewBatchAndDoesNotConfirmThePath() {
        var source = source(32);
        var intermediate = target(33);
        var target = target(34);
        saveCandidateFacts(source, 32);
        saveCandidateFacts(intermediate, 33);
        saveCandidateFacts(target, 34);
        retainDiscoveryLeg(source, intermediate, 1, true);
        retainDiscoveryLeg(intermediate, target, 2, true);

        var audit = CausalBenchmarkFinalPathAudit.load(jdbc);
        var result = audit.find(List.of(source.toString()), List.of(target.toString()));
        var acceptedTrace = Map.<String, Object>of("verdict", "ACCEPTED_LLM_SHADOW", "evidenceLevel", "SUPPORTED");

        assertThat(result.found()).isTrue();
        assertThat(result.allLegsConfirmed()).isFalse();
        assertThat(result.confirmedLegCount()).isZero();
        assertThat(result.reviewRequiredLegs()).hasSize(2);
        assertThat(CausalBenchmarkFinalPathAudit.confirmed(result, acceptedTrace))
                .isFalse();
        assertThat(CausalBenchmarkFinalPathAudit.decision(result, acceptedTrace))
                .isEqualTo("PATH_REQUIRES_REVIEW");

        var first = Map.<String, Object>of("id", "I01", "finalPathAudit", result.report());
        var second = Map.<String, Object>of("id", "I02", "finalPathAudit", result.report());
        assertThat(CausalBenchmarkFinalPathAudit.reviewBatch(List.of(first, second)))
                .satisfies(batch -> {
                    assertThat(batch)
                            .containsEntry("status", "READY")
                            .containsEntry("execution", "NOT_EXECUTED_NO_PROVIDER_AUTHORIZATION")
                            .containsEntry("uniqueLegCount", 2);
                    assertThat((List<?>) batch.get("legs"))
                            .allSatisfy(leg -> assertThat(((Map<?, ?>) leg).get("requestedByPairs"))
                                    .isEqualTo(List.of("I01", "I02")));
                });

        var reviewedLegs = CausalBenchmarkFinalPathAudit.pendingReviewBatch(List.of(first, second)).legs().stream()
                .map(leg -> new CausalBenchmarkFinalPathAudit.ReviewedLeg(
                        leg.causeEventId(), leg.effectEventId(), "final-path:" + leg.key(), "ACCEPT", "SUPPORTED"))
                .toList();
        var reviewed =
                audit.withReviewedLegs(reviewedLegs).find(List.of(source.toString()), List.of(target.toString()));
        assertThat(reviewed.allLegsConfirmed()).isTrue();
        assertThat(reviewed.confirmedLegCount()).isEqualTo(2);
        assertThat(reviewed.reviewRequiredLegs()).isEmpty();
        assertThat(reviewed.legs())
                .allSatisfy(leg -> assertThat(leg.get("evidenceStatus")).isEqualTo("CONFIRMED_BY_FINAL_REVIEW"));
        assertThat(CausalBenchmarkFinalPathAudit.confirmed(reviewed, acceptedTrace))
                .isTrue();
        assertThat(CausalBenchmarkFinalPathAudit.confirmed(
                        reviewed, Map.of("verdict", "REJECT", "evidenceLevel", "HYPOTHESIZED")))
                .isTrue();
        assertThat(CausalBenchmarkFinalPathAudit.decision(reviewed, acceptedTrace))
                .isEqualTo("PATH_CONFIRMED");
    }

    @Test
    void runFinalAuditPrefersALongerFullyConfirmedPathOverAShorterDiscoveryPath() {
        var source = source(35);
        var discoveryIntermediate = target(36);
        var firstConfirmedIntermediate = target(37);
        var secondConfirmedIntermediate = target(38);
        var target = target(39);
        saveCandidateFacts(source, 35);
        saveCandidateFacts(discoveryIntermediate, 36);
        saveCandidateFacts(firstConfirmedIntermediate, 37);
        saveCandidateFacts(secondConfirmedIntermediate, 38);
        saveCandidateFacts(target, 39);
        retainDiscoveryLeg(source, discoveryIntermediate, 1, true);
        retainDiscoveryLeg(discoveryIntermediate, target, 1, true);
        retainClaimLeg(source, firstConfirmedIntermediate, "EXPLICIT");
        retainClaimLeg(firstConfirmedIntermediate, secondConfirmedIntermediate, "EXPLICIT");
        retainClaimLeg(secondConfirmedIntermediate, target, "EXPLICIT");

        var result =
                CausalBenchmarkFinalPathAudit.load(jdbc).find(List.of(source.toString()), List.of(target.toString()));

        assertThat(result.found()).isTrue();
        assertThat(result.allLegsConfirmed()).isTrue();
        assertThat(result.hopCount()).isEqualTo(3);
        assertThat(result.eventIds())
                .containsExactly(source, firstConfirmedIntermediate, secondConfirmedIntermediate, target);
        assertThat(result.reviewRequiredLegs()).isEmpty();
    }

    @Test
    void runFinalAuditRereadIncludesAcceptedDecisionCreatedAfterThePreliminarySnapshot() {
        var source = source(40);
        var intermediate = target(41);
        var target = target(42);
        saveCandidateFacts(source, 40);
        saveCandidateFacts(intermediate, 41);
        saveCandidateFacts(target, 42);
        retainClaimLeg(source, intermediate, "EXPLICIT");

        var preliminary = CausalBenchmarkFinalPathAudit.load(jdbc);
        assertThat(preliminary
                        .find(List.of(source.toString()), List.of(target.toString()))
                        .found())
                .isFalse();

        var acceptedDecision = retainAcceptedDecision(intermediate, target);
        var finalSnapshot = CausalBenchmarkFinalPathAudit.load(jdbc);
        var result = finalSnapshot.find(List.of(source.toString()), List.of(target.toString()));

        assertThat(result.found()).isTrue();
        assertThat(result.allLegsConfirmed()).isTrue();
        assertThat(result.eventIds()).containsExactly(source, intermediate, target);
        assertThat(result.legs()).last().satisfies(leg -> {
            assertThat(leg)
                    .containsEntry("evidenceReference", acceptedDecision.toString())
                    .containsEntry("evidenceSource", "DECISION")
                    .containsEntry("evidenceKind", "SUPPORTED");
        });
    }

    @Test
    void currentRetainedButNotSelectedLegCanCompleteAMechanismBridge() {
        var source = source(30);
        var intermediate = target(31);
        var target = target(32);
        saveCandidateFacts(source, 30);
        saveCandidateFacts(intermediate, 31);
        saveCandidateFacts(target, 32);
        retainDiscoveryLeg(source, intermediate, 1, true);
        retainDiscoveryLeg(intermediate, target, 18, false);
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));

        assertThat(store.findMechanismBridges(List.of(request))).singleElement().satisfies(bridge -> {
            assertThat(bridge.request()).isEqualTo(request);
            assertThat(bridge.intermediates()).containsExactly(new EventVersionKey(intermediate, 1, 1));
            assertThat(bridge.candidateIds()).hasSize(2).doesNotHaveDuplicates();
            assertThat(bridge.retrievalRank()).isEqualTo(19);
        });
    }

    @Test
    void oneRetainedAdjacentLegRecoversAnOrderedFactInferencePath() {
        var source = source(33);
        var intermediate = target(34);
        var target = target(35);
        saveCandidateFacts(source, 33);
        saveCandidateFacts(intermediate, 34);
        saveCandidateFacts(target, 35);
        retainDiscoveryLeg(intermediate, target, 3, false);
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));

        assertThat(store.findMechanismBridges(List.of(request))).singleElement().satisfies(bridge -> {
            assertThat(bridge.intermediates()).containsExactly(new EventVersionKey(intermediate, 1, 1));
            assertThat(bridge.candidateIds()).hasSize(2).doesNotHaveDuplicates();
            assertThat(bridge.retrievalRank()).isEqualTo(1_003);
        });
    }

    @Test
    void oneGapFactInferenceDoesNotCrossAnImpossibleTimeOrder() {
        var source = source(50);
        var intermediate = target(49);
        var target = target(52);
        saveCandidateFacts(source, 50);
        saveCandidateFacts(intermediate, 49);
        saveCandidateFacts(target, 52);
        retainDiscoveryLeg(intermediate, target, 1, true);
        var request = new CausalAnalysisStore.MechanismRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));

        assertThat(store.findMechanismBridges(List.of(request))).isEmpty();
    }

    @Test
    void onlineAnalysisDoesNotLoadOrPersistMultiStepMechanisms() {
        var source = source(60);
        var intermediate = target(61);
        var target = target(62);
        saveCandidateFacts(source, 60);
        saveCandidateFacts(intermediate, 61);
        saveCandidateFacts(target, 62);
        retainDiscoveryLeg(source, intermediate, 1, true);
        retainDiscoveryLeg(intermediate, target, 18, false);
        var direct = manifest(target, 1, source);
        responder = CausalAnalysisPersistenceIT::mechanismSpeculativeForAll;

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        var analysisId = jdbc.sql("""
                SELECT analysis_id FROM causal_group_pairs WHERE group_id = :groupId AND rank = 1
                """)
                .param("groupId", direct.groupId())
                .query(UUID.class)
                .single();
        var detail = resultReader.findByAnalysisId(analysisId).orElseThrow();

        assertThat(detail.mechanismChain()).isEmpty();
        assertThat(detail.retrievedMechanisms()).isEmpty();
        assertThat(calls)
                .allSatisfy(input -> input.groups()
                        .forEach(group -> group.pairs()
                                .forEach(pair ->
                                        assertThat(pair.mechanismCandidates()).isEmpty())));
    }

    @Test
    void aBridgeArrivingAfterCompletionDoesNotReopenAnOnlinePair() {
        var source = source(10);
        var intermediate = target(11);
        var target = target(12);
        var directAndSecondLeg = manifest(target, 1, source, intermediate);
        responder = CausalAnalysisPersistenceIT::mechanismSpeculativeForAll;

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        assertThat(pairStatus(directAndSecondLeg, 1)).isEqualTo("COMPLETED:0");
        calls.clear();

        var lateFirstLeg = manifest(intermediate, 1, source);
        jdbc.sql("""
                UPDATE causal_target_groups
                SET created_at = (SELECT max(completed_at) + interval '1 second'
                                  FROM causal_analysis_results WHERE group_id = :completedGroup)
                WHERE group_id = :lateGroup
                """)
                .param("completedGroup", directAndSecondLeg.groupId())
                .param("lateGroup", lateFirstLeg.groupId())
                .update();
        responder = CausalAnalysisPersistenceIT::plausibleForAll;
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        assertThat(calls)
                .allSatisfy(input -> input.groups()
                        .forEach(group -> group.pairs()
                                .forEach(pair ->
                                        assertThat(pair.mechanismCandidates()).isEmpty())));
        assertThat(pairStatus(directAndSecondLeg, 1)).isEqualTo("COMPLETED:0");
        calls.clear();
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
        assertThat(calls).isEmpty();
    }

    @Test
    void retainedBridgeArrivingAfterCompletionDoesNotTriggerOnlineRedrive() {
        var source = source(40);
        var intermediate = target(41);
        var target = target(42);
        var directAndSecondLeg = manifest(target, 1, source, intermediate);
        responder = CausalAnalysisPersistenceIT::mechanismSpeculativeForAll;
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        calls.clear();

        saveCandidateFacts(source, 40);
        saveCandidateFacts(intermediate, 41);
        saveCandidateFacts(target, 42);
        retainDiscoveryLeg(source, intermediate, 1, true);
        retainDiscoveryLeg(intermediate, target, 18, false);
        jdbc.sql("""
                UPDATE candidate_search_runs
                SET created_at = (SELECT max(completed_at) + interval '1 second'
                                  FROM causal_analysis_results WHERE group_id = :completedGroup)
                WHERE run_id IN (SELECT active_run_id FROM candidate_target_state
                                 WHERE target_event_id IN (:intermediate, :target))
                """)
                .param("completedGroup", directAndSecondLeg.groupId())
                .param("intermediate", intermediate)
                .param("target", target)
                .update();
        responder = CausalAnalysisPersistenceIT::plausibleForAll;
        assertThat(store.findMechanismBridges(List.of(new CausalAnalysisStore.MechanismRequest(
                        new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1)))))
                .singleElement();
        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
        assertThat(calls).isEmpty();
        assertThat(pairStatus(directAndSecondLeg, 1)).isEqualTo("COMPLETED:0");
        assertThat(pairStatus(directAndSecondLeg, 2)).isEqualTo("COMPLETED:0");
    }

    @Test
    void mechanismContextThatPredatesTheAnalysisDoesNotCauseARedriveLoop() {
        var source = source(50);
        var intermediate = target(51);
        var target = target(52);
        manifest(intermediate, 1, source);
        var directAndSecondLeg = manifest(target, 1, source, intermediate);
        responder = CausalAnalysisPersistenceIT::mechanismSpeculativeForAll;

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);
        calls.clear();

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.IDLE);
        assertThat(calls).isEmpty();
        assertThat(pairStatus(directAndSecondLeg, 1)).isEqualTo("COMPLETED:0");
    }

    @Test
    void invalidationConsumedBeforeItsManifestKeepsThePairAwayFromTheLlm() {
        var targetId = target(100);
        var a = source(10);
        var b = source(11);
        var group = group(targetId, 1, List.of(a, b));
        var invalidated = group.pairs().getFirst();
        register.lifecycle(
                new LifecycleChange(
                        LifecycleChange.Type.INVALIDATED,
                        invalidated.candidateId(),
                        a,
                        targetId,
                        invalidated.lifecycleVersion() + 1,
                        invalidated.evaluationFingerprint()),
                UUID.randomUUID());
        register.manifest(group, GroupOrigin.ONLINE, UUID.randomUUID());
        bind(group);

        assertThat(analyze().runOnce()).isEqualTo(AnalyzeCausalBatch.Outcome.BATCH_COMPLETED);

        assertThat(calls)
                .singleElement()
                .satisfies(
                        input -> assertThat(input.groups().getFirst().pairs()).hasSize(1));
        assertThat(pairStatus(group, 1)).isEqualTo("STALE:0");
        assertThat(completions(group)).isEqualTo(1);
    }

    @Test
    void concurrentOlderManifestCannotReplaceANewerUncommittedOne() throws Exception {
        var targetId = target(100);
        var a = source(10);
        var newer = group(targetId, 5, List.of(a));
        var older = group(targetId, 4, List.of(a));
        var newerRegistered = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var online = executor.submit(() -> transactions.inTransaction(() -> {
                var outcome = register.manifest(newer, GroupOrigin.BACKFILL, UUID.randomUUID());
                newerRegistered.countDown();
                sleep(Duration.ofMillis(500));
                return outcome;
            }));
            assertThat(newerRegistered.await(5, TimeUnit.SECONDS)).isTrue();
            var late = executor.submit(() -> register.manifest(older, GroupOrigin.ONLINE, UUID.randomUUID()));

            assertThat(online.get(10, TimeUnit.SECONDS)).isEqualTo(CausalAnalysisStore.ManifestOutcome.REGISTERED);
            assertThat(late.get(10, TimeUnit.SECONDS)).isEqualTo(CausalAnalysisStore.ManifestOutcome.SUPERSEDED);
        }

        assertThat(jdbc.sql("SELECT current_group_id FROM causal_target_state WHERE target_event_id = :targetId")
                        .param("targetId", targetId)
                        .query(UUID.class)
                        .single())
                .isEqualTo(newer.groupId());
        assertThat(groupStatus(newer)).isEqualTo("READY");
    }

    @Test
    void reDrivenPairKeepsTheGroupInputSoAnIdenticalNewRunIsServedFromTheCache() {
        var targetId = target(100);
        var first = manifest(targetId, 1, source(10), source(11));
        responder = input -> withoutCandidate(
                plausibleForAll(input), input.groups().getFirst().pairs().get(1).ref());
        analyze().runOnce();
        responder = CausalAnalysisPersistenceIT::plausibleForAll;
        analyze().runOnce();
        assertThat(calls).hasSize(2);
        assertThat(jdbc.sql(
                                "SELECT count(DISTINCT group_input_fingerprint) FROM causal_analysis_results WHERE group_id = :groupId")
                        .param("groupId", first.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        var rerun = new TargetAnalysisGroup(
                null,
                targetId,
                UUID.randomUUID(),
                first.targetGeneration() + 1,
                first.selectedSetFingerprint(),
                1,
                1,
                first.pairs().stream()
                        .map(pair -> new GroupPair(
                                pair.candidateId(),
                                3,
                                pair.evaluationFingerprint(),
                                pair.sourceEventId(),
                                pair.rank(),
                                1,
                                1,
                                pair.impactExposure()))
                        .toList(),
                UUID.randomUUID(),
                UUID.randomUUID());
        register.manifest(rerun, GroupOrigin.ONLINE, UUID.randomUUID());
        bind(rerun);
        analyze().runOnce();

        assertThat(calls).hasSize(2);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_analysis_results
                WHERE group_id = :groupId AND reused_from_analysis_id IS NOT NULL
                """)
                        .param("groupId", rerun.groupId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    void lateLowerGenerationManifestDoesNotReplaceTheCurrentGroup() {
        var targetId = target(100);
        var a = source(10);
        var newer = manifest(targetId, 5, a);
        var older = group(targetId, 4, List.of(a));

        assertThat(register.manifest(older, GroupOrigin.BACKFILL, UUID.randomUUID()))
                .isEqualTo(CausalAnalysisStore.ManifestOutcome.SUPERSEDED);
        assertThat(jdbc.sql("SELECT current_group_id FROM causal_target_state WHERE target_event_id = :targetId")
                        .param("targetId", targetId)
                        .query(UUID.class)
                        .single())
                .isEqualTo(newer.groupId());
        assertThat(register.manifest(newer, GroupOrigin.BACKFILL, UUID.randomUUID()))
                .isEqualTo(CausalAnalysisStore.ManifestOutcome.DUPLICATE);
    }

    private AnalyzeCausalBatch analyze() {
        return analyze(Duration.ofMinutes(1), publisher);
    }

    private AnalyzeCausalBatch analyze(AnalysisBatchCapacity capacity) {
        return analyze(Duration.ofMinutes(1), publisher, settings, capacity);
    }

    private AnalyzeCausalBatch analyze(Duration clockOffset, CausalAssessmentPublisher assessmentPublisher) {
        return analyze(clockOffset, assessmentPublisher, settings);
    }

    private AnalyzeCausalBatch analyze(
            Duration clockOffset, CausalAssessmentPublisher assessmentPublisher, AnalysisSettings settings) {
        return analyze(clockOffset, assessmentPublisher, settings, AnalysisBatchCapacity.unlimited());
    }

    private AnalyzeCausalBatch analyze(
            Duration clockOffset,
            CausalAssessmentPublisher assessmentPublisher,
            AnalysisSettings settings,
            AnalysisBatchCapacity capacity) {
        var estimator = new CharacterTokenEstimator("it-estimator", 8_000, 0.15, 700);
        var assembler = new BatchAssembler(settings, estimator);
        RelationAnalyzer<AnalysisBatchInput, AnalysisBatchOutput> analyzer = new RelationAnalyzer<>() {
            @Override
            public AnalyzerDescriptor descriptor() {
                return new AnalyzerDescriptor(
                        "fake-llm", "it-v1", Map.of("promptVersion", "p1", "schemaVersion", "s1"));
            }

            @Override
            public AnalysisBatchOutput analyze(AnalysisBatchInput input) {
                calls.add(input);
                duringCall.accept(input);
                return responder.apply(input);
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

            @Override
            public Map<Pair, List<EvidenceItem>> loadClaims(Collection<Pair> pairs) {
                var result = new LinkedHashMap<Pair, List<EvidenceItem>>();
                pairs.forEach(pair -> {
                    if (claims.containsKey(pair)) result.put(pair, claims.get(pair));
                });
                return result;
            }

            @Override
            public DossierBatch loadDossiers(Collection<DossierRequest> requests) {
                var fallback = CausalAnalysisContextProvider.super.loadDossiers(requests);
                var versions = new LinkedHashMap<Pair, DossierVersion>();
                requests.forEach(request -> versions.put(
                        new Pair(request.source().eventId(), request.target().eventId()),
                        new DossierVersion(
                                request, hex("dependency-" + request), hex("dossier-" + request), List.of())));
                return new DossierBatch(fallback.contexts(), fallback.claims(), versions);
            }

            @Override
            public boolean dossiersCurrent(Collection<DossierVersion> dossiers) {
                return dossierCurrentAfterCall;
            }

            @Override
            public boolean lockDossiersCurrent(Collection<DossierVersion> dossiers) {
                return dossierCurrentAtCommit;
            }
        };
        var planner = new GroupPlanner(
                settings,
                new TemporalRelationAnalyzer("causal-temporal-v1"),
                assembler,
                analyzer.descriptor().canonical());
        return new AnalyzeCausalBatch(
                settings,
                store,
                provider,
                analyzer,
                estimator,
                assessmentPublisher,
                transactions,
                () -> Instant.now().plus(clockOffset),
                telemetry,
                planner,
                assembler,
                capacity);
    }

    private UUID target(int day) {
        return event(day, true);
    }

    private UUID source(int day) {
        return event(day, false);
    }

    private UUID source(int day, List<EvidenceItem> items) {
        var id = UUID.randomUUID();
        contexts.put(new EventVersionKey(id, 1, 1), context(id, day, items));
        return id;
    }

    private UUID event(int day, boolean target) {
        var id = UUID.randomUUID();
        var statement = "Statement " + day;
        var item = new EvidenceItem(
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                target ? "Reuters" : "AP",
                Instant.parse("2026-10-01T00:00:00Z"),
                "en",
                statement,
                hex("prov" + id),
                null,
                provenance(statement));
        contexts.put(new EventVersionKey(id, 1, 1), context(id, day, List.of(item)));
        return id;
    }

    private static EvidenceItem.Provenance provenance(String quote) {
        var hash = hex(quote);
        return new EvidenceItem.Provenance(hash, 0, quote.length(), hash);
    }

    private void saveCandidateFacts(UUID eventId, int day) {
        var start = Instant.parse("2026-01-01T00:00:00Z").plus(Duration.ofDays(day));
        candidateFacts.apply(
                UUID.randomUUID(),
                new CandidateEventFacts(
                        eventId,
                        1,
                        1,
                        1,
                        CandidateEventType.MARKET_MOVEMENT,
                        start,
                        start.plus(Duration.ofDays(1)),
                        CandidateEventFacts.TimeGranularity.DAY,
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                        CandidateEventFacts.IdentityStatus.CONFIRMED,
                        List.of()));
        // These fixtures install their own retained search runs. Prevent the scheduled candidate worker from
        // concurrently replacing the causal group under test with an unrelated generated selection group.
        jdbc.sql("""
                UPDATE candidate_target_state SET processed_revision = dirty_revision
                WHERE target_event_id = :eventId
                """).param("eventId", eventId).update();
    }

    private void saveUnknownCandidateFacts(UUID eventId, int day) {
        var start = Instant.parse("2026-01-01T00:00:00Z").plus(Duration.ofDays(day));
        candidateFacts.apply(
                UUID.randomUUID(),
                new CandidateEventFacts(
                        eventId,
                        1,
                        1,
                        1,
                        null,
                        start,
                        start.plus(Duration.ofDays(1)),
                        CandidateEventFacts.TimeGranularity.DAY,
                        CandidateEventFacts.LifecycleStatus.OCCURRED,
                        CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                        CandidateEventFacts.IdentityStatus.CONFIRMED,
                        List.of(),
                        CandidateEventFacts.TimeBasis.STATED,
                        null,
                        "NOVEL_EVENT_" + day,
                        "UNCLASSIFIED",
                        1));
        jdbc.sql("""
                UPDATE candidate_target_state SET processed_revision = dirty_revision
                WHERE target_event_id = :eventId
                """).param("eventId", eventId).update();
    }

    private UUID retainClaimLeg(UUID causeId, UUID effectId, String kind) {
        var linkId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO candidate_claim_links (
                    link_id, cause_event_id, effect_event_id, status, strongest_kind,
                    publisher_count, link_fingerprint, version
                ) VALUES (:linkId, :causeId, :effectId, 'ACTIVE', :kind, 1, :fingerprint, 1)
                """)
                .param("linkId", linkId)
                .param("causeId", causeId)
                .param("effectId", effectId)
                .param("kind", kind)
                .param("fingerprint", hex("claim-link" + linkId))
                .update();
        return linkId;
    }

    private void retainPendingPropositionLeg(UUID causeId, UUID effectId) {
        var bindingId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO candidate_proposition_pending (
                    binding_id, proposition_id, status, resolved_event_id, unresolved_mention_id,
                    unresolved_side, admissible_event_ids, binding_fingerprint, version
                ) VALUES (
                    :bindingId, :propositionId, 'PENDING_EFFECT_BINDING', :causeId, :mentionId,
                    'EFFECT', CAST(:admissibleEventIds AS uuid[]), :fingerprint, 1
                )
                """)
                .param("bindingId", bindingId)
                .param("propositionId", UUID.randomUUID())
                .param("causeId", causeId)
                .param("mentionId", UUID.randomUUID())
                .param("admissibleEventIds", "{" + effectId + "}")
                .param("fingerprint", hex("pending-proposition" + bindingId))
                .update();
    }

    private UUID retainAcceptedDecision(UUID sourceId, UUID targetId) {
        var hypothesisId = UUID.randomUUID();
        var decisionId = UUID.randomUUID();
        var analysisId = UUID.randomUUID();
        var now = Instant.now().atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                INSERT INTO relation_hypotheses (
                    hypothesis_id, source_event_id, target_event_id, relation_family, status, revision,
                    latest_decision_version, latest_target_generation, created_at, updated_at
                ) VALUES (
                    :hypothesisId, :sourceId, :targetId, 'INFLUENCE', 'ACTIVE', 1, 0, 1, :now, :now
                )
                """)
                .param("hypothesisId", hypothesisId)
                .param("sourceId", sourceId)
                .param("targetId", targetId)
                .param("now", now)
                .update();
        jdbc.sql("""
                INSERT INTO causal_decisions (
                    decision_id, hypothesis_id, decision_version, analysis_id, target_generation, outcome,
                    recommended_relation_type, accepted_relation_type, authority, reason_codes, support_profile,
                    support_score, verification_policy_version, scoring_policy_version, decision_policy_version,
                    input_fingerprint, decided_at, evidence_level
                ) VALUES (
                    :decisionId, :hypothesisId, 1, :analysisId, 1, 'ACCEPT', 'CAUSES', 'CAUSES', 'POLICY',
                    '["FINAL_REREAD_TEST"]'::jsonb,
                    '{"scoringPolicyVersion":"final-path-reread-it","supportScore":1.0}'::jsonb,
                    1.0, 'final-path-reread-it', 'final-path-reread-it', 'final-path-reread-it',
                    :fingerprint, :now, 'SUPPORTED'
                )
                """)
                .param("decisionId", decisionId)
                .param("hypothesisId", hypothesisId)
                .param("analysisId", analysisId)
                .param("fingerprint", hex("decision" + decisionId))
                .param("now", now)
                .update();
        jdbc.sql("""
                UPDATE relation_hypotheses
                SET status='ACCEPTED', revision=2, latest_decision_id=:decisionId,
                    latest_decision_version=1, updated_at=:now
                WHERE hypothesis_id=:hypothesisId
                """)
                .param("decisionId", decisionId)
                .param("now", now)
                .param("hypothesisId", hypothesisId)
                .update();
        return decisionId;
    }

    private void retainDiscoveryLeg(UUID sourceId, UUID targetId, int rank, boolean selected) {
        var runId = UUID.randomUUID();
        var dirtyRevision =
                jdbc.sql("""
                SELECT dirty_revision FROM candidate_target_state WHERE target_event_id = :targetId
                """).param("targetId", targetId).query(Long.class).single();
        var targetFingerprint =
                candidateFacts.find(targetId).orElseThrow().fingerprint().value();
        var sourceFingerprint =
                candidateFacts.find(sourceId).orElseThrow().fingerprint().value();
        jdbc.sql("""
                INSERT INTO candidate_search_runs (
                    run_id, target_event_id, dirty_revision, target_event_facts_version, target_membership_version,
                    target_snapshot_version, target_facts_fingerprint, config_generation, search_version,
                    config_fingerprint, pool_fingerprint, config_snapshot, pool_size_before, pool_size_after,
                    pool_truncated, selected_count, retained_not_selected_count, ineligible_counts,
                    correlation_id, causation_id
                ) VALUES (
                    :runId, :targetId, :dirtyRevision, 1, 1, 1, :targetFingerprint, 1, 'mechanism-it',
                    :configFingerprint, :poolFingerprint, '{}'::jsonb, 1, 1, FALSE, :selectedCount,
                    :retainedCount, '{}'::jsonb, :correlationId, :causationId
                )
                """)
                .param("runId", runId)
                .param("targetId", targetId)
                .param("dirtyRevision", dirtyRevision)
                .param("targetFingerprint", targetFingerprint)
                .param("configFingerprint", hex("config"))
                .param("poolFingerprint", hex("pool" + runId))
                .param("selectedCount", selected ? 1 : 0)
                .param("retainedCount", selected ? 0 : 1)
                .param("correlationId", UUID.randomUUID())
                .param("causationId", UUID.randomUUID())
                .update();
        jdbc.sql("""
                INSERT INTO candidate_selection_results (
                    run_id, source_event_id, target_event_id, selection_status, rank,
                    evaluation_fingerprint, source_event_facts_version, source_membership_version,
                    source_snapshot_version, source_facts_fingerprint, score, temporal_proximity_score,
                    entity_overlap_score, type_compatibility_score, shared_entity_count,
                    time_distance_seconds, reason_codes, origin
                ) VALUES (
                    :runId, :sourceId, :targetId, :status, :rank, :evaluationFingerprint,
                    1, 1, 1, :sourceFingerprint, 0.8, 0.8, 0.8, 0.8, 1, 86400,
                    '[]'::jsonb, 'IMPACT_EXPOSURE'
                )
                """)
                .param("runId", runId)
                .param("sourceId", sourceId)
                .param("targetId", targetId)
                .param("status", selected ? "SELECTED" : "NOT_SELECTED")
                .param("rank", rank)
                .param("evaluationFingerprint", hex("evaluation" + runId))
                .param("sourceFingerprint", sourceFingerprint)
                .update();
        jdbc.sql("""
                UPDATE candidate_target_state SET active_run_id = :runId, processed_revision = dirty_revision
                WHERE target_event_id = :targetId
                """).param("runId", runId).param("targetId", targetId).update();
    }

    private static EventContext context(UUID id, int day, List<EvidenceItem> items) {
        var start = Instant.parse("2026-01-01T00:00:00Z").plus(Duration.ofDays(day));
        return new EventContext(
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
                new EvidenceSet(1, 1, hex("set" + id + items.size()), false, items));
    }

    private TargetAnalysisGroup manifest(UUID targetId, long generation, UUID... sources) {
        var group = group(targetId, generation, List.of(sources));
        register.manifest(group, GroupOrigin.ONLINE, UUID.randomUUID());
        bind(group);
        return group;
    }

    /** Registers the pre-assessment hypothesis binding of every pair, as validation would. */
    private void bind(TargetAnalysisGroup group) {
        group.pairs()
                .forEach(pair -> register.binding(binding(group, pair, hypothesisOf(group, pair)), UUID.randomUUID()));
    }

    private static HypothesisBinding binding(TargetAnalysisGroup group, GroupPair pair, UUID hypothesisId) {
        return new HypothesisBinding(
                hypothesisId,
                pair.candidateId(),
                pair.lifecycleVersion(),
                pair.evaluationFingerprint(),
                group.runId(),
                group.targetGeneration(),
                pair.sourceEventId(),
                group.targetEventId(),
                "INFLUENCE",
                hex("discovery" + pair.candidateId() + group.runId()));
    }

    private static UUID hypothesisOf(TargetAnalysisGroup group, GroupPair pair) {
        return UUID.nameUUIDFromBytes(("h" + pair.sourceEventId() + group.targetEventId()).getBytes());
    }

    private static TargetAnalysisGroup group(UUID targetId, long generation, List<UUID> sources) {
        return group(targetId, generation, sources, true);
    }

    private static TargetAnalysisGroup group(
            UUID targetId, long generation, List<UUID> sources, boolean impactExposure) {
        var pairs = new ArrayList<GroupPair>();
        for (int index = 0; index < sources.size(); index++) {
            pairs.add(new GroupPair(
                    UUID.nameUUIDFromBytes(("c" + targetId + sources.get(index)).getBytes()),
                    1,
                    hex("eval" + targetId + sources.get(index)),
                    sources.get(index),
                    index + 1,
                    1,
                    1,
                    impactExposure));
        }
        var runId = UUID.nameUUIDFromBytes(("run" + targetId + generation).getBytes());
        return new TargetAnalysisGroup(
                null, targetId, runId, generation, hex("set" + targetId + generation), 1, 1, pairs, runId, runId);
    }

    private long resultCount(TargetAnalysisGroup group, String quality) {
        return jdbc.sql(
                        "SELECT count(*) FROM causal_analysis_results WHERE group_id = :groupId AND quality_status = :quality")
                .param("groupId", group.groupId())
                .param("quality", quality)
                .query(Long.class)
                .single();
    }

    private long completions(TargetAnalysisGroup group) {
        return jdbc.sql("""
                SELECT count(*) FROM outbox_events WHERE event_type = 'causal-assessment.completed'
                  AND (payload->>'targetGroupId')::uuid = :groupId
                """).param("groupId", group.groupId()).query(Long.class).single();
    }

    private String pairStatus(TargetAnalysisGroup group, int rank) {
        return jdbc.sql("""
                SELECT status || ':' || redrive_count FROM causal_group_pairs WHERE group_id = :groupId AND rank = :rank
                """)
                .param("groupId", group.groupId())
                .param("rank", rank)
                .query(String.class)
                .single();
    }

    private String groupStatus(TargetAnalysisGroup group) {
        return jdbc.sql("SELECT status FROM causal_target_groups WHERE group_id = :groupId")
                .param("groupId", group.groupId())
                .query(String.class)
                .single();
    }

    private static AnalysisBatchOutput plausibleForAll(AnalysisBatchInput input) {
        return plausibleForAll(input, false);
    }

    private static AnalysisBatchOutput plausibleForAll(AnalysisBatchInput input, boolean schemaRepaired) {
        var groups = input.groups().stream()
                .map(group -> new AnalysisBatchOutput.OutputGroup(
                        group.ref(),
                        group.pairs().stream()
                                .map(pair -> {
                                    var evidence = input.evidence().stream()
                                            .filter(item -> item.eventRef().equals(pair.sourceEventRef()))
                                            .findFirst()
                                            .orElseThrow()
                                            .ref();
                                    return new AnalysisBatchOutput.OutputPair(pair.ref(), supported(evidence));
                                })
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
                        schemaRepaired,
                        "{}"));
    }

    private static AnalysisBatchOutput undeterminedForAll(AnalysisBatchInput input) {
        var groups = input.groups().stream()
                .map(group -> new AnalysisBatchOutput.OutputGroup(
                        group.ref(),
                        group.pairs().stream()
                                .map(pair -> new AnalysisBatchOutput.OutputPair(
                                        pair.ref(),
                                        new CausalAssessment(
                                                null,
                                                CausalAssessment.Conclusion.UNDETERMINED,
                                                List.of(),
                                                0.2,
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                List.of("NO_COUNTER_EVIDENCE_PROVIDED"),
                                                List.of(),
                                                "More mechanism context is required.")))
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
                        hex("request-undetermined"),
                        hex("response-undetermined"),
                        false,
                        "{}"));
    }

    private static AnalysisBatchOutput mechanismSpeculativeForAll(AnalysisBatchInput input) {
        var groups = input.groups().stream()
                .map(group -> new AnalysisBatchOutput.OutputGroup(
                        group.ref(),
                        group.pairs().stream()
                                .map(pair -> new AnalysisBatchOutput.OutputPair(
                                        pair.ref(),
                                        new CausalAssessment(
                                                null,
                                                CausalAssessment.Conclusion.UNDETERMINED,
                                                List.of(),
                                                0.2,
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                List.of("MECHANISM_SPECULATIVE"),
                                                List.of("A grounded path is required."),
                                                "More mechanism context is required.")))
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
                        hex("request-mechanism-speculative"),
                        hex("response-mechanism-speculative"),
                        false,
                        "{}"));
    }

    private static AnalysisBatchOutput withoutCandidate(AnalysisBatchOutput output, String candidateRef) {
        return new AnalysisBatchOutput(
                output.groups().stream()
                        .map(group -> new AnalysisBatchOutput.OutputGroup(
                                group.groupRef(),
                                group.pairs().stream()
                                        .filter(pair -> !pair.candidateRef().equals(candidateRef))
                                        .toList(),
                                group.comparativeOrder().stream()
                                        .filter(ref -> !ref.equals(candidateRef))
                                        .toList(),
                                List.of(),
                                List.of(),
                                List.of()))
                        .toList(),
                List.of(),
                output.call());
    }

    private static AnalysisBatchOutput hypotheticalFor(AnalysisBatchOutput output, String groupRef) {
        return new AnalysisBatchOutput(
                output.groups().stream()
                        .map(group -> !group.groupRef().equals(groupRef)
                                ? group
                                : new AnalysisBatchOutput.OutputGroup(
                                        group.groupRef(),
                                        group.pairs().stream()
                                                .map(pair -> new AnalysisBatchOutput.OutputPair(
                                                        pair.candidateRef(),
                                                        new CausalAssessment(
                                                                CausalAssessment.RelationType.CONTRIBUTES_TO,
                                                                CausalAssessment.Conclusion.SUPPORTED,
                                                                List.of(),
                                                                0.95,
                                                                List.of(new MechanismStep(
                                                                        1,
                                                                        "SOURCE",
                                                                        "TARGET",
                                                                        "Guess.",
                                                                        List.of(),
                                                                        MechanismStep.Support.HYPOTHETICAL,
                                                                        List.of())),
                                                                List.of(),
                                                                List.of(),
                                                                List.of(),
                                                                List.of("MECHANISM_SPECULATIVE"),
                                                                List.of(),
                                                                "Speculative link.")))
                                                .toList(),
                                        group.comparativeOrder(),
                                        List.of(),
                                        List.of(),
                                        List.of()))
                        .toList(),
                List.of(),
                output.call());
    }

    /** Strict v2 assessment backed by one evidence item of the source. */
    static CausalAssessment supported(String evidence) {
        return new CausalAssessment(
                CausalAssessment.RelationType.CONTRIBUTES_TO,
                CausalAssessment.Conclusion.SUPPORTED,
                List.of("MECHANISM_GROUNDED"),
                0.5,
                List.of(new MechanismStep(
                        1,
                        "SOURCE",
                        "TARGET",
                        "The deal shifted the market.",
                        List.of(evidence),
                        MechanismStep.Support.SUPPORTED,
                        List.of())),
                List.of(
                        new EvidenceLink(
                                evidence,
                                EvidenceLink.Role.EXPLICIT_CAUSAL_CLAIM,
                                EvidenceLink.Position.SUPPORTS,
                                EvidenceLink.TargetKind.RELATION,
                                EvidenceLink.RELATION_REF,
                                EvidenceLink.AssertionMode.EXPLICIT,
                                EvidenceLink.Strength.MODERATE,
                                "States the link."),
                        new EvidenceLink(
                                evidence,
                                EvidenceLink.Role.MECHANISM_STATEMENT,
                                EvidenceLink.Position.SUPPORTS,
                                EvidenceLink.TargetKind.MECHANISM_STEP,
                                "s1",
                                EvidenceLink.AssertionMode.EXPLICIT,
                                EvidenceLink.Strength.MODERATE,
                                "Describes the source.")),
                List.of(),
                List.of(),
                List.of("NO_COUNTER_EVIDENCE_PROVIDED"),
                List.of(),
                "Plausible link.");
    }

    private static String hex(String value) {
        return CausalFingerprint.sha256(value);
    }
}
