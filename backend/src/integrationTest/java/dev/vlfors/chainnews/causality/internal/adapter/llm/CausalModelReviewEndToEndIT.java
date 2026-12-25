package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.TestcontainersConfiguration;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisDetail;
import dev.vlfors.chainnews.causality.analysisresults.CausalAnalysisResultReader;
import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProcessModelReview;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationReader;
import dev.vlfors.chainnews.validation.internal.application.decision.DecideCausalAssessment;
import dev.vlfors.chainnews.validation.internal.application.hypothesis.RegisterRelationHypotheses;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentNotification;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTargetSet;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * RC-11.9 fake-provider E2E: a policy decision travels through the real validation outbox, the causality request
 * consumer, the Terra/Sol worker with the production adjudicator and a scripted provider, and back through the
 * real validation consumer. This compatibility path uses schema-1 review messages and shadow mode.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalModelReviewEndToEndIT {

    private static final Duration LEASE = Duration.ofMinutes(1);

    @Autowired
    RegisterRelationHypotheses registerHypotheses;

    @Autowired
    CausalDecisionStore decisionStore;

    @Autowired
    DecideCausalAssessment decider;

    @Autowired
    ActiveEventRelationReader activeRelations;

    @Autowired
    CausalModelReviewWorkStore work;

    @Autowired
    CausalModelReviewStore reviews;

    @Autowired
    CausalModelReviewPublisher reviewPublisher;

    @Autowired
    CausalModelReviewRequestStore requests;

    @Autowired
    CausalModelReviewCallStore calls;

    @Autowired
    CausalityTransactions causalityTransactions;

    @Autowired
    CausalityTelemetry causalityTelemetry;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcClient jdbc;

    @MockitoBean
    CausalAnalysisResultReader analysisReader;

    private final Set<UUID> delivered = new HashSet<>();
    private final List<String> providerTiers = new ArrayList<>();
    private final AtomicReference<Instant> now = new AtomicReference<>();

    @BeforeEach
    void isolateFromOtherReviewWork() {
        jdbc.sql("""
                UPDATE causal_model_review_work SET status = 'COMPLETED', claimed_until = NULL,
                    completed_at = now(), updated_at = now()
                WHERE status IN ('PENDING', 'CLAIMED')
                """).update();
        now.set(Instant.now().truncatedTo(ChronoUnit.MICROS).plusSeconds(5));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONTRIBUTES_TO", "CAUSES"})
    void lunaAcceptIsDecidedByPolicyWithoutAnyModelReview(String type) {
        var pair = registeredPair();

        decide(pair, 1, "SUPPORTED", type);

        assertThat(decisions(pair)).containsExactly("ACCEPT:POLICY");
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).isPresent();
        assertThat(outbox(pair, "causal-model-review.requested")).isEmpty();
        assertThat(reviewTrail(pair)).isEmpty();
    }

    @Test
    void terraConfirmsDegradedLunaSupportAndStaysShadow() {
        var pair = registeredPair();
        deferDegradedLunaSupport(pair);

        deliverReviewRequests(pair);
        runWorker(pair, Map.of("TERRA", evidence -> accept("CAUSES", evidence)));
        deliverCompletedReviews(pair);

        assertThat(providerTiers).containsExactly("TERRA");
        assertThat(reviewTrail(pair)).containsExactly("TERRA:LLM_ACCEPT");
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY", "ACCEPT:LLM");
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId()))
                .as("shadow mode")
                .isEmpty();
        assertThat(applications(pair)).containsExactly("APPLIED");
        // REL-56: every decision records its evidence level, and an LLM ACCEPT is never only HYPOTHESIZED.
        assertThat(jdbc.sql("""
                SELECT authority || ':' || evidence_level FROM causal_decisions WHERE hypothesis_id = :id
                ORDER BY decision_version
                """)
                        .param("id", pair.hypothesisId())
                        .query(String.class)
                        .list())
                .hasSize(2)
                .allMatch(level -> !level.endsWith(":") && !level.equals("LLM:HYPOTHESIZED"));
    }

    @Test
    void terraRejectOfLunaSupportEscalatesToSolWhoseRejectIsFinal() {
        var pair = registeredPair();
        deferDegradedLunaSupport(pair);

        deliverReviewRequests(pair);
        var script = Map.<String, Function<String, String>>of(
                "TERRA", evidence -> reject(evidence), "SOL", evidence -> reject(evidence));
        runWorker(pair, script);
        deliverCompletedReviews(pair);

        assertThat(outbox(pair, "causal-model-review.pending-sol"))
                .as("Terra conflict goes to graph only")
                .hasSize(1);
        assertThat(outbox(pair, "causal-model-review.completed"))
                .as("only Sol is terminal")
                .singleElement()
                .satisfies(payload -> assertThat(payload).contains("\"tier\": \"SOL\""));

        assertThat(providerTiers).containsExactly("TERRA", "SOL");
        assertThat(reviewTrail(pair)).containsExactly("TERRA:LLM_REJECT", "SOL:LLM_REJECT");
        assertThat(jdbc.sql("""
                SELECT previous_review_id = (SELECT review_id FROM causal_model_reviews
                    WHERE hypothesis_id = :id AND model_tier = 'TERRA')
                FROM causal_model_reviews WHERE hypothesis_id = :id AND model_tier = 'SOL'
                """)
                        .param("id", pair.hypothesisId())
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY", "REJECT:LLM");
        // REL-56: the model reject stays on record against a later model accept of the same hypothesis.
        assertThat(decisionStore.latestModelReject(pair.hypothesisId()))
                .hasValueSatisfying(
                        decision -> assertThat(decision.outcome().name()).isEqualTo("REJECT"));
    }

    @Test
    void historyLinksLunaTerraSolAndDecisionAndRedeliveryChangesNothing() {
        var pair = registeredPair();
        deferDegradedLunaSupport(pair);
        var lunaAnalysis = jdbc.sql("SELECT analysis_id FROM causal_decisions WHERE hypothesis_id = :id")
                .param("id", pair.hypothesisId())
                .query(UUID.class)
                .single();
        deliverReviewRequests(pair);
        var script = Map.<String, Function<String, String>>of(
                "TERRA", evidence -> reject(evidence), "SOL", evidence -> reject(evidence));
        runWorker(pair, script);
        deliverCompletedReviews(pair);

        var chain = jdbc.sql("""
                SELECT model_tier, review_id, previous_review_id, analysis_id, correlation_id, causation_id
                FROM causal_model_reviews WHERE hypothesis_id = :id
                ORDER BY CASE model_tier WHEN 'TERRA' THEN 1 ELSE 2 END
                """)
                .param("id", pair.hypothesisId())
                .query((row, n) -> Map.<String, Object>of(
                        "tier",
                        row.getString("model_tier"),
                        "review",
                        row.getObject("review_id", UUID.class),
                        "previous",
                        Optional.ofNullable(row.getObject("previous_review_id", UUID.class)),
                        "analysis",
                        row.getObject("analysis_id", UUID.class),
                        "correlation",
                        row.getObject("correlation_id", UUID.class),
                        "causation",
                        row.getObject("causation_id", UUID.class)))
                .list();
        assertThat(chain).hasSize(2);
        var terra = chain.get(0);
        var sol = chain.get(1);
        assertThat(terra)
                .containsEntry("tier", "TERRA")
                .containsEntry("analysis", lunaAnalysis)
                .containsEntry("previous", Optional.empty());
        assertThat(sol)
                .containsEntry("tier", "SOL")
                .containsEntry("analysis", lunaAnalysis)
                .containsEntry("previous", Optional.of(terra.get("review")));
        assertThat(terra.get("correlation"))
                .as("one correlation across the cascade")
                .isEqualTo(sol.get("correlation"));
        assertThat(terra.get("causation"))
                .as("Terra is caused by the validation request")
                .isEqualTo(jdbc.sql("""
                SELECT event_id FROM outbox_events WHERE event_type = 'causal-model-review.requested' AND partition_key = :id
                """)
                        .param("id", pair.hypothesisId().toString())
                        .query(UUID.class)
                        .single());
        assertThat(jdbc.sql("""
                SELECT review_id FROM causal_decisions WHERE hypothesis_id = :id AND authority = 'LLM'
                """)
                        .param("id", pair.hypothesisId())
                        .query(UUID.class)
                        .single())
                .as("the final decision references the Sol review")
                .isEqualTo(sol.get("review"));
        assertThat(applications(pair)).containsExactly("APPLIED");

        var before = List.of(decisions(pair), reviewTrail(pair), applications(pair), List.copyOf(providerTiers));
        delivered.clear();
        deliverReviewRequests(pair);
        runWorker(pair, script);
        deliverCompletedReviews(pair);
        assertThat(List.of(decisions(pair), reviewTrail(pair), applications(pair), List.copyOf(providerTiers)))
                .as("redelivered request and verdicts are no-ops")
                .isEqualTo(before);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_model_review_requests r WHERE r.hypothesis_id = :id
                """)
                        .param("id", pair.hypothesisId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void terraUnresolvedIsAFinalDeferAndDoesNotRequestAnotherReview() {
        var pair = registeredPair();
        decide(pair, 1, "UNDETERMINED", "CONTRIBUTES_TO");

        deliverReviewRequests(pair);
        runWorker(pair, Map.of("TERRA", evidence -> unresolved(evidence)));
        deliverCompletedReviews(pair);

        assertThat(providerTiers).containsExactly("TERRA");
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY", "DEFER:LLM");
        assertThat(outbox(pair, "causal-model-review.requested"))
                .as("no escalation loop")
                .hasSize(1);
    }

    /** REL-61: a re-analysis that asks Terra the same pair question reuses the verdict without a model call. */
    @Test
    void sameReviewQuestionAfterARegroupReusesTheVerdictWithoutCallingTheModel() {
        var pair = registeredPair();
        decide(pair, 1, "UNDETERMINED", "CONTRIBUTES_TO");
        deliverReviewRequests(pair);
        runWorker(pair, Map.of("TERRA", evidence -> unresolved(evidence)));
        deliverCompletedReviews(pair);

        // The target group changed (new generation), the pair's own evidence and Luna's answer did not.
        decide(pair, 2, "UNDETERMINED", "CONTRIBUTES_TO");
        deliverReviewRequests(pair);
        runWorker(pair, Map.of("TERRA", evidence -> accept("CONTRIBUTES_TO", evidence)));
        deliverCompletedReviews(pair);

        assertThat(providerTiers).as("one paid Terra call").containsExactly("TERRA");
        assertThat(reviewTrail(pair)).containsExactly("TERRA:LLM_UNRESOLVED", "TERRA:LLM_UNRESOLVED");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_model_review_keys WHERE hypothesis_id = :id AND reused_from_review_id IS NOT NULL
                """)
                        .param("id", pair.hypothesisId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY", "DEFER:LLM", "DEFER:POLICY", "DEFER:LLM");

        var fresh = jdbc.sql("""
                SELECT call_id::text AS id, model, input_tokens, output_tokens, cached_input_tokens
                FROM causal_model_review_calls WHERE hypothesis_id=:id
                """)
                .param("id", pair.hypothesisId())
                .query((row, number) -> new BenchmarkCost.Usage(
                        row.getString("id"),
                        new BenchmarkCost.PriceKey("scripted-provider", row.getString("model")),
                        "terra",
                        row.getLong("input_tokens"),
                        row.getLong("output_tokens"),
                        row.getLong("cached_input_tokens"),
                        false))
                .single();
        var reused = jdbc.sql("""
                SELECT review_id::text AS id FROM causal_model_review_keys
                WHERE hypothesis_id=:id AND reused_from_review_id IS NOT NULL
                """)
                .param("id", pair.hypothesisId())
                .query((row, number) ->
                        new BenchmarkCost.Usage(row.getString("id"), fresh.priceKey(), "terra", null, null, null, true))
                .single();
        var prices = Map.of(
                fresh.priceKey(),
                new BenchmarkCost.Price(new BigDecimal("1"), new BigDecimal("2"), new BigDecimal("0.5")));
        var cost = BenchmarkCost.estimate(List.of(fresh, reused), prices, "persisted-review-fixture-v1", null);

        assertThat(cost.costStatus()).isEqualTo(BenchmarkCost.ESTIMATED_PROVIDER_UNAVAILABLE);
        assertThat(cost.estimatedUsd()).isPositive();
        assertThat(cost.missingUsage()).isEmpty();
        assertThat(cost.missingPrices()).isEmpty();
    }

    @Test
    void hardBlockedDeferIsAuditedWithoutCallingAnyModelOrChangingTheDecision() {
        var pair = registeredPair();
        var v2 = decisionDetail(pair, 1, "SUPPORTED", "CONTRIBUTES_TO", "PASSED");
        var v1 = new CausalAnalysisDetail(
                1,
                v2.analysisId(),
                v2.batchId(),
                v2.targetGroupId(),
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
                v2.analysisVersion(),
                v2.groupInputFingerprint(),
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
                null,
                null,
                v2.qualityStatus(),
                null,
                null,
                v2.completedAt(),
                null,
                null,
                List.of());
        when(analysisReader.findByAnalysisId(v1.analysisId())).thenReturn(Optional.of(v1));
        decider.handle(notify(v2));
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY");

        deliverReviewRequests(pair);
        runWorker(pair, Map.of());
        deliverCompletedReviews(pair);

        assertThat(providerTiers).isEmpty();
        assertThat(reviewTrail(pair)).containsExactly("LUNA:TECHNICAL_BLOCKED");
        assertThat(outbox(pair, "causal-model-review.completed"))
                .singleElement()
                .satisfies(payload -> assertThat(payload).contains("ASSESSMENT_CONTRACT_UNSUPPORTED"));
        assertThat(decisions(pair))
                .as("technical block never reaches the decision lifecycle")
                .containsExactly("DEFER:POLICY");
    }

    @Test
    void lateTerraVerdictForASupersededDeferIsStaleAndKeepsTheNewerRelation() {
        var pair = registeredPair();
        decide(pair, 1, "UNDETERMINED", "CONTRIBUTES_TO");
        deliverReviewRequests(pair);
        runWorker(pair, Map.of("TERRA", CausalModelReviewEndToEndIT::reject));
        assertThat(reviewTrail(pair)).containsExactly("TERRA:LLM_REJECT");

        // The verdict is already in the outbox when the next generation supersedes the defer.
        decide(pair, 2, "SUPPORTED", "CONTRIBUTES_TO");
        var relation = activeRelations.activeForHypothesis(pair.hypothesisId()).orElseThrow();

        deliverCompletedReviews(pair);

        assertThat(decisions(pair)).containsExactly("DEFER:POLICY", "ACCEPT:POLICY");
        assertThat(applications(pair)).containsExactly("STALE");
        assertThat(activeRelations.activeForHypothesis(pair.hypothesisId())).contains(relation);
    }

    @Test
    void providerCrashIsPaidForOnceAndEndsAsATechnicalBlock() {
        var pair = registeredPair();
        decide(pair, 1, "UNDETERMINED", "CONTRIBUTES_TO");
        deliverReviewRequests(pair);

        var worker = worker(Map.of("TERRA", evidence -> {
            throw new Crash();
        }));
        assertThatThrownBy(worker::runOnce).isInstanceOf(Crash.class);
        now.set(now.get().plus(LEASE).plusSeconds(1));
        assertThat(worker.runOnce()).isEqualTo(ProcessModelReview.Outcome.COMPLETED);
        deliverCompletedReviews(pair);

        assertThat(providerTiers).containsExactly("TERRA");
        assertThat(reviewTrail(pair)).containsExactly("TERRA:TECHNICAL_BLOCKED");
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY");
    }

    // ---- pipeline steps ------------------------------------------------------------------------------------

    private record Pair(UUID source, UUID target, UUID candidate, UUID hypothesisId) {}

    private Pair registeredPair() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var candidate = UUID.randomUUID();
        registerHypotheses.register(targetSet(target, 1, candidate, source));
        return new Pair(
                source,
                target,
                candidate,
                HypothesisIdentity.influence(source, target).hypothesisId());
    }

    private void decide(Pair pair, long generation, String conclusion, String type) {
        decider.handle(notify(decisionDetail(pair, generation, conclusion, type, "PASSED")));
    }

    private void deferDegradedLunaSupport(Pair pair) {
        decider.handle(notify(decisionDetail(pair, 1, "SUPPORTED", "CAUSES", "DEGRADED")));
        assertThat(decisions(pair)).containsExactly("DEFER:POLICY");
        assertThat(outbox(pair, "causal-model-review.requested"))
                .singleElement()
                .asString()
                .contains("QUALITY_DEGRADED");
    }


    /** validation outbox -> causality request consumer. */
    private void deliverReviewRequests(Pair pair) {
        var consumer = context.getBean(
                bean("dev.vlfors.chainnews.causality.internal.adapter.messaging.CausalModelReviewConsumer"));
        undelivered(pair, "causal-model-review.requested")
                .forEach(payload -> ReflectionTestUtils.invokeMethod(consumer, "reviewRequested", payload));
    }

    /** causality outbox -> validation consumer. */
    private void deliverCompletedReviews(Pair pair) {
        var consumer =
                context.getBean(bean("dev.vlfors.chainnews.validation.internal.adapter.messaging.ValidationConsumer"));
        undelivered(pair, "causal-model-review.completed")
                .forEach(payload -> ReflectionTestUtils.invokeMethod(consumer, "modelReviewCompleted", payload));
    }

    private void runWorker(Pair pair, Map<String, Function<String, String>> script) {
        var worker = worker(script);
        while (worker.runOnce() != ProcessModelReview.Outcome.IDLE) {}
    }

    private ProcessModelReview worker(Map<String, Function<String, String>> script) {
        ChatModel chatModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                var user =
                        objectMapper.readTree(prompt.getInstructions().getLast().getText());
                var tier = user.get("tier").asString();
                providerTiers.add(tier);
                var evidence = user.get("analysis")
                        .get("evidenceCatalog")
                        .get(0)
                        .get("evidenceId")
                        .asString();
                var response = script.get(tier);
                if (response == null) throw new AssertionError("unexpected " + tier + " call");
                return new ChatResponse(
                        List.of(new Generation(new AssistantMessage(response.apply(evidence)))),
                        ChatResponseMetadata.builder()
                                .usage(new DefaultUsage(100, 20))
                                .build());
            }

            @Override
            public ChatOptions getOptions() {
                return ChatOptions.builder().build();
            }
        };
        var adjudicator = new LlmCausalModelAdjudicator(
                () -> chatModel,
                CausalModelReviewResources.load(),
                objectMapper,
                "terra-model",
                "sol-model",
                causalityTelemetry,
                0,
                0,
                0,
                0,
                calls,
                now::get);
        return new ProcessModelReview(
                work,
                reviews,
                reviewPublisher,
                requests,
                analysisReader,
                adjudicator,
                now::get,
                causalityTransactions,
                LEASE,
                Duration.ofSeconds(10),
                Duration.ofMinutes(1),
                3,
                causalityTelemetry);
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    private CausalAnalysisDetail decisionDetail(
            Pair pair, long generation, String conclusion, String type, String quality) {
        if (generation > 1)
            registerHypotheses.register(targetSet(pair.target(), generation, pair.candidate(), pair.source()));
        var analysisId = UUID.randomUUID();
        var runId = UUID.nameUUIDFromBytes(("run" + pair.target() + generation).getBytes());
        var evidence = hex("evidence" + pair.source());
        var start = Instant.parse("2026-01-10T00:00:00Z");
        // Stable evidence across generations is part of the review reuse contract.
        var catalog = new CausalAnalysisDetail.CatalogEvidence(
                pair.source(),
                evidence,
                UUID.nameUUIDFromBytes(("mention" + evidence).getBytes()),
                UUID.nameUUIDFromBytes(("article" + evidence).getBytes()),
                "AP",
                evidence,
                1,
                false,
                start,
                "A strike interrupted supply before prices rose.");
        var detail = new CausalAnalysisDetail(
                CausalAnalysisDetail.CONTRACT_VERSION,
                analysisId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                pair.hypothesisId(),
                "INFLUENCE",
                pair.candidate(),
                1,
                hex("eval" + pair.candidate()),
                runId,
                generation,
                pair.source(),
                pair.target(),
                new CausalAnalysisDetail.EventSnapshot(
                        pair.source(), 1, hex("fs"), "STRIKE", start, start.plusSeconds(86_400),
                        "DAY", "OCCURRED", 1, 1, hex("source-evidence"), false),
                new CausalAnalysisDetail.EventSnapshot(
                        pair.target(), 1, hex("ft"), "PRICE", start.plusSeconds(864_000), start.plusSeconds(950_400),
                        "DAY", "OCCURRED", 1, 1, hex("target-evidence"), false),
                "causal-analysis-v2",
                hex("group" + generation),
                hex("input" + analysisId),
                hex("context"),
                new CausalAnalysisDetail.Temporal(
                        "BEFORE", "COMPATIBLE", 777_600L, List.of("SOURCE_ENDS_BEFORE_TARGET"), "causal-temporal-v1"),
                type,
                conclusion,
                List.of("MECHANISM_GROUNDED"),
                0.6,
                List.of(new CausalAnalysisDetail.MechanismStep(
                        1, "s1", "SOURCE", "TARGET", "change", List.of(evidence), "SUPPORTED", List.of())),
                List.of(
                        new CausalAnalysisDetail.EvidenceLink(
                                evidence, "EXPLICIT_CAUSAL_CLAIM", "SUPPORTS", "RELATION", "RELATION",
                                "EXPLICIT", "STRONG", "The strike interrupted supply."),
                        new CausalAnalysisDetail.EvidenceLink(
                                evidence, "MECHANISM_STATEMENT", "SUPPORTS", "MECHANISM_STEP", "s1",
                                "EXPLICIT", "STRONG", "Supply fell before the price increase.")),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(catalog),
                quality,
                null,
                null,
                Instant.now(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of());
        // Validation, admission and dispatch read the same immutable analysis.
        when(analysisReader.findByAnalysisId(analysisId)).thenReturn(Optional.of(detail));
        when(analysisReader.stillCurrent(detail)).thenReturn(true);
        return detail;
    }

    private static ValidationTargetSet targetSet(UUID target, long generation, UUID candidate, UUID source) {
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

    private static AssessmentNotification notify(CausalAnalysisDetail detail) {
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

    private static String accept(String type, String evidence) {
        return verdict("LLM_ACCEPT", "\"" + type + "\"", evidence, "COMPATIBLE", "MECHANISM_GROUNDED");
    }

    private static String reject(String evidence) {
        return verdict("LLM_REJECT", "null", evidence, "COMPATIBLE", "CORRELATION_ONLY");
    }

    private static String unresolved(String evidence) {
        return verdict("LLM_UNRESOLVED", "null", evidence, "INDETERMINATE", "INSUFFICIENT_EVIDENCE");
    }

    private static String verdict(String outcome, String type, String evidence, String temporalBasis, String reason) {
        return """
                {"outcome":"%s","relationType":%s,"confidence":0.8,"reasonCodes":["%s"],"evidenceIds":["%s"],\
                "temporalBasis":"%s","mechanismStatus":"FULLY_GROUNDED","alternativeCauseAssessment":"LOWER",\
                "rationale":"Scripted verdict."}""".formatted(outcome, type, reason, evidence, temporalBasis);
    }

    // ---- observations --------------------------------------------------------------------------------------

    private List<String> undelivered(Pair pair, String eventType) {
        return jdbc
                .sql("""
                SELECT event_id, payload::text AS payload FROM outbox_events
                WHERE event_type = :type AND partition_key = :id ORDER BY created_at, event_id
                """)
                .param("type", eventType)
                .param("id", pair.hypothesisId().toString())
                .query((row, n) -> Map.entry(row.getObject("event_id", UUID.class), row.getString("payload")))
                .list()
                .stream()
                .filter(entry -> delivered.add(entry.getKey()))
                .map(Map.Entry::getValue)
                .toList();
    }

    private List<String> outbox(Pair pair, String eventType) {
        return jdbc.sql("SELECT payload::text FROM outbox_events WHERE event_type = :type AND partition_key = :id")
                .param("type", eventType)
                .param("id", pair.hypothesisId().toString())
                .query(String.class)
                .list();
    }

    private List<String> decisions(Pair pair) {
        return jdbc.sql("""
                SELECT outcome || ':' || authority FROM causal_decisions WHERE hypothesis_id = :id ORDER BY decision_version
                """)
                .param("id", pair.hypothesisId())
                .query(String.class)
                .list();
    }

    private List<String> reviewTrail(Pair pair) {
        return jdbc.sql("""
                SELECT model_tier || ':' || outcome FROM causal_model_reviews WHERE hypothesis_id = :id
                ORDER BY CASE model_tier WHEN 'LUNA' THEN 1 WHEN 'TERRA' THEN 2 ELSE 3 END
                """)
                .param("id", pair.hypothesisId())
                .query(String.class)
                .list();
    }

    private List<String> applications(Pair pair) {
        return jdbc.sql("SELECT outcome FROM causal_model_review_applications WHERE hypothesis_id = :id")
                .param("id", pair.hypothesisId())
                .query(String.class)
                .list();
    }

    private static Class<?> bean(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private static String hex(String value) {
        return ValidationFingerprint.sha256(value);
    }

    private static final class Crash extends Error {
        Crash() {
            super("simulated worker crash", null, false, false);
        }
    }
}
