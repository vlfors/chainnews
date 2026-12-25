package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewPublisher;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewRequestStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalProviderRouteAttemptStore;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewKey;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewAdmissionDecision;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** PostgreSQL acceptance of the immutable Luna -> Terra -> Sol audit and its durable hand-offs. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalModelReviewPersistenceIT {
    private static final Instant REVIEWED_AT = Instant.parse("2026-05-01T12:00:00Z");

    @Autowired
    CausalModelReviewStore reviews;

    @Autowired
    CausalModelReviewRequestStore requests;

    @Autowired
    CausalModelReviewPublisher publisher;

    @Autowired
    CausalModelReviewWorkStore work;

    @Autowired
    CausalModelReviewExport export;

    @Autowired
    CausalModelReviewCallStore calls;

    @Autowired
    CausalProviderRouteAttemptStore routeAttempts;

    @Autowired
    JdbcClient jdbc;

    @Test
    void persistedReviewAdmissionPreflightQueriesMatchTheMigratedSchema() {
        assertThat(CausalBenchmarkReviewAdmissionPreflight.read(jdbc, Instant.parse("2199-01-01T00:00:00Z")))
                .containsEntry("outcome", "PASSED")
                .containsEntry("expectedPolicy", "luna-escalation-v1");
    }

    @Test
    void persistsImmutableLunaTerraSolHistoryAndDurableEscalationWork() {
        var hypothesisId = UUID.randomUUID();
        var decisionId = UUID.randomUUID();
        var analysisId = UUID.randomUUID();
        var candidateId = UUID.randomUUID();
        var sourceId = UUID.randomUUID();
        var targetId = UUID.randomUUID();

        var luna = review(
                hypothesisId,
                candidateId,
                analysisId,
                null,
                CausalModelTier.LUNA,
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                "1");
        assertThat(reviews.record(luna)).isEqualTo(luna.reviewId());
        assertThat(reviews.record(luna))
                .as("recovered worker reuses its paid result")
                .isEqualTo(luna.reviewId());

        var terraRequest = request(
                decisionId,
                hypothesisId,
                analysisId,
                candidateId,
                sourceId,
                targetId,
                luna.reviewId(),
                CausalModelTier.TERRA,
                "2");
        assertThat(requests.register(terraRequest, "{\"verdict\":\"DEFER\"}", false))
                .isTrue();
        assertThat(requests.register(terraRequest, "{\"verdict\":\"DEFER\"}", false))
                .isFalse();

        var terra = review(
                hypothesisId,
                candidateId,
                analysisId,
                luna.reviewId(),
                CausalModelTier.TERRA,
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                "3");
        assertThat(reviews.record(terra)).isEqualTo(terra.reviewId());
        publisher.pendingSol(terra.reviewId(), terraRequest, terra);

        var solRequest = request(
                decisionId,
                hypothesisId,
                analysisId,
                candidateId,
                sourceId,
                targetId,
                terra.reviewId(),
                CausalModelTier.SOL,
                "4");
        assertThat(requests.register(solRequest, "{\"verdict\":\"LLM_UNRESOLVED\"}", false))
                .isTrue();
        assertThat(exported(hypothesisId).pendingSol())
                .as("Terra is latest and Sol is queued")
                .isTrue();
        var sol = review(
                hypothesisId,
                candidateId,
                analysisId,
                terra.reviewId(),
                CausalModelTier.SOL,
                CausalModelReviewOutcome.LLM_REJECT,
                "5");
        assertThat(reviews.record(sol)).isEqualTo(sol.reviewId());
        var solExport = exported(hypothesisId);
        assertThat(solExport.pendingSol()).as("Sol answered").isFalse();
        assertThat(solExport.reviewCount()).isEqualTo(3);
        assertThat(solExport.candidateId()).isEqualTo(candidateId);
        assertThat(solExport.model()).isEqualTo("sol-model");
        assertThat(solExport.inputFingerprint()).isEqualTo(fingerprint("5"));
        assertThat(solExport.tier()).isEqualTo("SOL");
        assertThat(solExport.outcome()).isEqualTo("LLM_REJECT");
        assertThat(export.find(hypothesisId)).contains(solExport);

        assertThat(reviews.find(hypothesisId, fingerprint("3"), CausalModelTier.TERRA, "adjudication-v2"))
                .contains(terra);
        assertThat(jdbc.sql("""
                SELECT string_agg(model_tier || ':' || outcome || ':' || coalesce(previous_review_id::text, '-'), ','
                    ORDER BY CASE model_tier WHEN 'LUNA' THEN 1 WHEN 'TERRA' THEN 2 ELSE 3 END)
                FROM causal_model_reviews WHERE hypothesis_id=:id
                """).param("id", hypothesisId).query(String.class).single())
                .isEqualTo("LUNA:LLM_UNRESOLVED:-,TERRA:LLM_UNRESOLVED:" + luna.reviewId() + ",SOL:LLM_REJECT:"
                        + terra.reviewId());
        assertThat(jdbc.sql("""
                SELECT string_agg(next_tier || ':' || status, ',' ORDER BY next_tier)
                FROM causal_model_review_requests WHERE decision_id=:id
                """).param("id", decisionId).query(String.class).single())
                .isEqualTo("SOL:PENDING,TERRA:PENDING");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_model_review_work w
                JOIN causal_model_review_requests r ON r.request_id=w.request_id
                WHERE r.decision_id=:id AND w.status='PENDING'
                """).param("id", decisionId).query(Long.class).single())
                .isEqualTo(2);
        assertThat(jdbc.sql("""
                SELECT topic || ':' || (payload->>'tier') || ':' || (payload->>'outcome')
                FROM outbox_events WHERE aggregate_id=:id AND event_type='causal-model-review.pending-sol'
                """)
                        .param("id", terra.reviewId())
                        .query(String.class)
                        .single())
                .isEqualTo("causal-model-review.pending-sol.v1:TERRA:LLM_UNRESOLVED");

        assertThatThrownBy(() -> jdbc.sql("UPDATE causal_model_reviews SET model='tampered' WHERE review_id=:id")
                        .param("id", terra.reviewId())
                        .update())
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void lunaEscalationQueuesOnceForTheSameHypothesisMaterialAndTierAcrossChannels() {
        var hypothesis = UUID.randomUUID();
        var analysis = UUID.randomUUID();
        var candidate = UUID.randomUUID();
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var first = request(
                UUID.randomUUID(), hypothesis, analysis, candidate, source, target, null, CausalModelTier.TERRA, "d");
        var duplicateChannel = request(
                UUID.randomUUID(), hypothesis, analysis, candidate, source, target, null, CausalModelTier.TERRA, "d");
        var admission = new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.PRIMARY,
                100,
                List.of("UNDETERMINED_REQUIRES_REVIEW"),
                "luna-escalation-v1",
                false);

        assertThat(requests.register(first, "{}", false, admission)).isTrue();
        assertThat(requests.register(duplicateChannel, "{}", false, admission)).isFalse();
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_model_review_requests
                WHERE hypothesis_id=:hypothesis AND input_fingerprint=:fingerprint
                  AND next_tier='TERRA' AND admission_policy_version=:policy
                """)
                        .param("hypothesis", hypothesis)
                        .param("fingerprint", first.inputFingerprint())
                        .param("policy", admission.policyVersion())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void v5TechnicalRedrivePreservesAdmissionAuditMetadata() {
        var decision = UUID.randomUUID();
        var request = request(
                decision,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "e");
        var admission = new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.MECHANISM_DISCOVERY,
                75,
                List.of("MECHANISM_DISCOVERY_REQUIRED", "PARTIAL_GROUNDED_PATH"),
                "review-admission-v5-evidence-first",
                false);
        assertThat(requests.register(request, "{}", false, admission)).isTrue();
        terminal(request.requestId());

        assertThat(work.redriveTechnical(REVIEWED_AT.plusSeconds(1), 2)).isTrue();
        assertThat(jdbc.sql("""
                SELECT admission_outcome || ':' || admission_priority || ':' || admission_policy_version
                FROM causal_model_review_requests WHERE decision_id=:decision AND review_generation=2
                """).param("decision", decision).query(String.class).single())
                .isEqualTo("MECHANISM_DISCOVERY:75:review-admission-v5-evidence-first");
    }

    @Test
    void aChangedModelOrReviewKeyStoresItsOwnFinalVerdict() {
        var hypothesisId = UUID.randomUUID();
        var candidateId = UUID.randomUUID();
        var analysisId = UUID.randomUUID();
        var first = finalReview(hypothesisId, candidateId, analysisId, "terra-a", CausalModelReviewOutcome.LLM_REJECT);
        var repeat =
                finalReview(hypothesisId, candidateId, analysisId, "terra-a", CausalModelReviewOutcome.LLM_UNRESOLVED);
        var otherModel =
                finalReview(hypothesisId, candidateId, analysisId, "terra-b", CausalModelReviewOutcome.LLM_REJECT);
        var keyA = "a".repeat(64);
        var keyB = "b".repeat(64);

        assertThat(reviews.record(first, keyA)).isEqualTo(first.reviewId());
        assertThat(reviews.recordOrLoad(repeat, keyA)).isEqualTo(first);
        assertThat(reviews.record(otherModel, keyB)).isEqualTo(otherModel.reviewId());
        assertThat(reviews.findFinal(hypothesisId, "terra-a", ModelReviewKey.FINAL_SCHEMA, keyA)
                        .orElseThrow()
                        .reviewId())
                .isEqualTo(first.reviewId());
        assertThat(reviews.findFinal(hypothesisId, "terra-b", ModelReviewKey.FINAL_SCHEMA, keyB)
                        .orElseThrow()
                        .reviewId())
                .isEqualTo(otherModel.reviewId());
        assertThat(reviews.find(hypothesisId, fingerprint("f"), CausalModelTier.TERRA, "adjudication-v7"))
                .isEmpty();
    }

    @Test
    void terminalProviderFailureCreatesOneNewRequestGenerationAfterCooldown() {
        var decision = UUID.randomUUID();
        var request = request(
                decision,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "6");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();
        jdbc.sql("""
                UPDATE causal_model_review_work SET status='COMPLETED', completed_at=:now, next_redrive_at=:now,
                    last_error_code='ADJUDICATOR_PROVIDERCALLEXCEPTION' WHERE request_id=:id
                """)
                .param("id", request.requestId())
                .param("now", REVIEWED_AT.atOffset(ZoneOffset.UTC))
                .update();

        assertThat(work.redriveTechnical(REVIEWED_AT.plusSeconds(1), 2)).isTrue();
        var generation2 = requestId(decision, 2);
        terminal(generation2);
        assertThat(work.redriveTechnical(REVIEWED_AT.plusSeconds(1), 2)).isTrue();
        var generation3 = requestId(decision, 3);
        terminal(generation3);
        assertThat(work.redriveTechnical(REVIEWED_AT.plusSeconds(1), 2)).isFalse();
        assertThat(jdbc.sql("""
                SELECT string_agg(review_generation || ':' || status, ',' ORDER BY review_generation)
                FROM causal_model_review_requests WHERE decision_id=:id
                """).param("id", decision).query(String.class).single())
                .isEqualTo("1:PENDING,2:PENDING,3:PENDING");
        assertThat(jdbc.sql("SELECT status FROM causal_model_review_work WHERE request_id=:id")
                        .param("id", request.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("REDRIVEN");
        assertThat(jdbc.sql("SELECT count(*) FROM causal_model_review_work WHERE status='PENDING'")
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    void anExpiredPayerLeaseCanBeTakenOverAndTheDurableCallStaysOneRow() {
        var request = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "c");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();
        calls.begin(request, "adjudication-v3", "terra-model", REVIEWED_AT);
        calls.complete(
                request, "adjudication-v3", "{\"outcome\":\"LLM_REJECT\"}", 10, 4, 0L, 20, REVIEWED_AT.plusSeconds(1));
        var key = "e".repeat(64);
        assertThat(reviews.claimPayer(
                        request.hypothesisId(), CausalModelTier.TERRA, key, REVIEWED_AT, REVIEWED_AT.plusSeconds(30)))
                .isTrue();
        assertThat(reviews.claimPayer(
                        request.hypothesisId(),
                        CausalModelTier.TERRA,
                        key,
                        REVIEWED_AT.plusSeconds(10),
                        REVIEWED_AT.plusSeconds(40)))
                .isFalse();
        assertThat(reviews.claimPayer(
                        request.hypothesisId(),
                        CausalModelTier.TERRA,
                        key,
                        REVIEWED_AT.plusSeconds(30),
                        REVIEWED_AT.plusSeconds(90)))
                .isTrue();
        assertThat(calls.begin(request, "adjudication-v3", "terra-model", REVIEWED_AT.plusSeconds(31))
                        .state())
                .isEqualTo(CausalModelReviewCallStore.State.COMPLETED);
        assertThat(jdbc.sql("SELECT count(*) FROM causal_model_review_calls WHERE hypothesis_id = :id")
                        .param("id", request.hypothesisId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void concurrentPostgresPayerClaimsPermitExactlyOneScriptedProviderDispatch() throws Exception {
        var request = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "1");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();
        var reviewKey = "9".repeat(64);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var providerCalls = new AtomicInteger();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var worker = (Callable<Boolean>) () -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("workers did not start");
                var payer = reviews.claimPayer(
                        request.hypothesisId(),
                        CausalModelTier.TERRA,
                        reviewKey,
                        REVIEWED_AT,
                        REVIEWED_AT.plusSeconds(30));
                if (payer) providerCalls.incrementAndGet(); // scripted provider dispatch
                return payer;
            };
            var first = executor.submit(worker);
            var second = executor.submit(worker);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(providerCalls).hasValue(1);
        }
    }

    @Test
    void providerRouteLifecycleIsAppendOnlyAndKeepsTheActualProviderModel() {
        var request = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "2");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();
        var attempt = routeAttempts.started(request, "adjudication-v7", "groq", "qwen/qwen3.8-27b", 1, REVIEWED_AT);
        routeAttempts.failed(
                attempt,
                request,
                "adjudication-v7",
                "groq",
                "qwen/qwen3.8-27b",
                1,
                "OUTCOME_UNKNOWN",
                "PROVIDER_TIMEOUT",
                Duration.ofMillis(250),
                REVIEWED_AT.plusMillis(250));

        assertThat(jdbc.sql("""
                SELECT event_version || ':' || status || ':' || provider || ':' || provider_model || ':' ||
                    route_ordinal || ':' || coalesce(error_code, '-')
                FROM causal_provider_route_attempt_events WHERE attempt_id=:id ORDER BY event_version
                """).param("id", attempt).query(String.class).list())
                .containsExactly(
                        "1:STARTED:groq:qwen/qwen3.8-27b:1:-",
                        "2:OUTCOME_UNKNOWN:groq:qwen/qwen3.8-27b:1:PROVIDER_TIMEOUT");
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE causal_provider_route_attempt_events SET provider_model='tampered' WHERE attempt_id=:id
                """).param("id", attempt).update()).isInstanceOf(DataAccessException.class);
    }

    @Test
    void durableCallFenceReusesResponseAndNeverRedispatchesUnknownOutcome() {
        var request = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "7");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();

        assertThat(calls.begin(request, "adjudication-v3", "terra-model", REVIEWED_AT)
                        .state())
                .isEqualTo(CausalModelReviewCallStore.State.STARTED);
        assertThat(calls.begin(request, "adjudication-v3", "terra-model", REVIEWED_AT.plusSeconds(1))
                        .state())
                .as("an in-flight call cannot be paid for a second time")
                .isEqualTo(CausalModelReviewCallStore.State.OUTCOME_UNKNOWN);

        calls.complete(
                request,
                "adjudication-v3",
                "{\"outcome\":\"LLM_REJECT\"}",
                100,
                20,
                5L,
                250,
                REVIEWED_AT.plusSeconds(2));
        assertThat(calls.begin(request, "adjudication-v3", "terra-model", REVIEWED_AT.plusSeconds(3)))
                .satisfies(call -> {
                    assertThat(call.state()).isEqualTo(CausalModelReviewCallStore.State.COMPLETED);
                    assertThat(call.response()).contains("LLM_REJECT");
                    assertThat(call.inputTokens()).isEqualTo(100);
                    assertThat(call.outputTokens()).isEqualTo(20);
                });
        assertThat(jdbc.sql("SELECT attempt_count FROM causal_model_review_calls WHERE request_id=:id")
                        .param("id", request.requestId())
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void leaseRecoveryAddsAStableChildClaimAttemptWithoutReplacingHistory() {
        var request = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "d");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();
        jdbc.sql("UPDATE causal_model_review_work SET available_at = :at WHERE request_id = :id")
                .param("at", REVIEWED_AT.minus(Duration.ofDays(1)).atOffset(ZoneOffset.UTC))
                .param("id", request.requestId())
                .update();

        assertThat(work.claim(REVIEWED_AT, Duration.ofMinutes(1))).isPresent();
        assertThat(work.claim(REVIEWED_AT.plusSeconds(61), Duration.ofMinutes(1)))
                .isPresent();

        var attempts = jdbc.sql("""
                SELECT claim_attempt_id::text || ':' || coalesce(parent_claim_attempt_id::text, '-') || ':' || claim_reason
                FROM causal_model_review_claim_attempts WHERE request_id = :id ORDER BY attempt_number
                """)
                .param("id", request.requestId())
                .query(String.class)
                .list();
        assertThat(attempts).hasSize(2);
        var firstId = attempts.getFirst().substring(0, attempts.getFirst().indexOf(':'));
        assertThat(attempts.getFirst()).endsWith(":-:PENDING");
        assertThat(attempts.getLast()).contains(":" + firstId + ":LEASE_RECOVERY");
    }

    @Test
    @Transactional
    void reviewClaimsRotateAcrossTargetsBeforeServingTheSameTargetAgain() {
        var now = Instant.parse("2199-01-01T12:00:00Z");
        jdbc.sql("UPDATE causal_model_review_work SET available_at=:later WHERE status='PENDING'")
                .param("later", now.plus(Duration.ofDays(1)).atOffset(ZoneOffset.UTC))
                .update();
        var sharedTarget = UUID.randomUUID();
        var otherTarget = UUID.randomUUID();
        var firstForSharedTarget = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                sharedTarget,
                null,
                CausalModelTier.TERRA,
                "f1");
        var secondForSharedTarget = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                sharedTarget,
                null,
                CausalModelTier.TERRA,
                "f2");
        var forOtherTarget = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                otherTarget,
                null,
                CausalModelTier.TERRA,
                "f3");
        for (var request : List.of(firstForSharedTarget, secondForSharedTarget, forOtherTarget)) {
            assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false))
                    .isTrue();
        }
        availableAt(firstForSharedTarget.requestId(), now.minusSeconds(3));
        availableAt(secondForSharedTarget.requestId(), now.minusSeconds(2));
        availableAt(forOtherTarget.requestId(), now.minusSeconds(1));

        var first = work.claim(now, Duration.ofMinutes(1)).orElseThrow();
        assertThat(first.requestId()).isEqualTo(firstForSharedTarget.requestId());
        work.complete(first.requestId(), now.plusSeconds(1));
        var second = work.claim(now.plusSeconds(2), Duration.ofMinutes(1)).orElseThrow();
        assertThat(second.requestId()).isEqualTo(forOtherTarget.requestId());
        work.complete(second.requestId(), now.plusSeconds(3));
        assertThat(jdbc.sql("SELECT status FROM causal_model_review_work WHERE request_id=:id")
                        .param("id", secondForSharedTarget.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("PENDING");
    }

    @Test
    @Transactional
    void targetFairnessCannotMoveLowPriorityReviewAheadOfGroundedWork() {
        var now = Instant.parse("2199-01-02T12:00:00Z");
        jdbc.sql("UPDATE causal_model_review_work SET available_at=:later WHERE status='PENDING'")
                .param("later", now.plus(Duration.ofDays(1)).atOffset(ZoneOffset.UTC))
                .update();
        var strongTarget = UUID.randomUUID();
        var weakTarget = UUID.randomUUID();
        var firstStrong = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                strongTarget,
                null,
                CausalModelTier.TERRA,
                "a1");
        var secondStrong = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                strongTarget,
                null,
                CausalModelTier.TERRA,
                "a2");
        var weak = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                weakTarget,
                null,
                CausalModelTier.TERRA,
                "a3");
        var strongAdmission = new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.PRIMARY, 95, List.of("EXACT_RELATION_CLAIM_REVIEW"), "test", false);
        var weakAdmission = new ReviewAdmissionDecision(
                ReviewAdmissionDecision.Outcome.RECALL_AUDIT, 20, List.of("DETERMINISTIC_RECALL_AUDIT"), "test", true);
        assertThat(requests.register(firstStrong, "{}", false, strongAdmission)).isTrue();
        assertThat(requests.register(secondStrong, "{}", false, strongAdmission))
                .isTrue();
        assertThat(requests.register(weak, "{}", false, weakAdmission)).isTrue();
        availableAt(firstStrong.requestId(), now.minusSeconds(3));
        availableAt(secondStrong.requestId(), now.minusSeconds(2));
        availableAt(weak.requestId(), now.minusSeconds(1));

        var first = work.claim(now, Duration.ofMinutes(1)).orElseThrow();
        assertThat(first.requestId()).isEqualTo(firstStrong.requestId());
        work.complete(first.requestId(), now.plusSeconds(1));
        var second = work.claim(now.plusSeconds(2), Duration.ofMinutes(1)).orElseThrow();

        assertThat(second.requestId()).isEqualTo(secondStrong.requestId());
        assertThat(jdbc.sql("SELECT status FROM causal_model_review_work WHERE request_id=:id")
                        .param("id", weak.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("PENDING");
    }

    @Test
    void budgetBlockIsDurableAndResumesWithoutConsumingAnAttempt() {
        var request = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "e");
        assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false)).isTrue();

        assertThat(work.blockForBudget(REVIEWED_AT)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("SELECT status || ':' || attempt_count FROM causal_model_review_work WHERE request_id=:id")
                        .param("id", request.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("BUDGET_BLOCKED:0");
        assertThat(jdbc.sql("SELECT state FROM causal_model_review_scheduling_current WHERE request_id=:id")
                        .param("id", request.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("BUDGET_BLOCKED");
        assertThat(work.claim(REVIEWED_AT, Duration.ofMinutes(1))).isEmpty();

        assertThat(work.resumeBudgetBlocked(REVIEWED_AT.plusSeconds(1))).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT status || ':' || attempt_count || ':' || provider_attempt_count
                FROM causal_model_review_work WHERE request_id=:id
                """)
                        .param("id", request.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("PENDING:0:0");
        assertThat(jdbc.sql("SELECT state FROM causal_model_review_scheduling_current WHERE request_id=:id")
                        .param("id", request.requestId())
                        .query(String.class)
                        .single())
                .isEqualTo("READY");
    }

    @Test
    void spendWindowSumsOnlyCompletedCallTokensPerTier() {
        var window = Instant.parse("2099-01-02T00:00:00Z");
        var terra = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "8");
        var sol = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.SOL,
                "9");
        var inFlight = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "a");
        var beforeWindow = request(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                CausalModelTier.TERRA,
                "b");
        for (var request : List.of(terra, sol, inFlight, beforeWindow)) {
            assertThat(requests.register(request, "{\"verdict\":\"DEFER\"}", false))
                    .isTrue();
            calls.begin(request, "adjudication-v3", request.nextTier().name().toLowerCase(), window.minusSeconds(60));
        }
        calls.complete(terra, "adjudication-v3", "{}", 1_000, 200, 0L, 10, window.plusSeconds(1));
        calls.complete(sol, "adjudication-v3", "{}", 300, 40, null, 10, window.plusSeconds(2));
        calls.complete(beforeWindow, "adjudication-v3", "{}", 9_999, 9_999, null, 10, window.minusSeconds(1));

        assertThat(calls.tokensSince(window))
                .containsExactlyInAnyOrder(
                        new CausalModelReviewCallStore.TierTokens(CausalModelTier.TERRA, 1_000, 200),
                        new CausalModelReviewCallStore.TierTokens(CausalModelTier.SOL, 300, 40));
    }

    private UUID requestId(UUID decisionId, int generation) {
        return jdbc.sql(
                        "SELECT request_id FROM causal_model_review_requests WHERE decision_id=:id AND review_generation=:generation")
                .param("id", decisionId)
                .param("generation", generation)
                .query(UUID.class)
                .single();
    }

    private void availableAt(UUID requestId, Instant at) {
        jdbc.sql("UPDATE causal_model_review_work SET available_at=:at WHERE request_id=:id")
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("id", requestId)
                .update();
    }

    private void terminal(UUID requestId) {
        jdbc.sql("""
                UPDATE causal_model_review_work SET status='COMPLETED', completed_at=:now, next_redrive_at=:now,
                    last_error_code='ADJUDICATOR_PROVIDERCALLEXCEPTION' WHERE request_id=:id
                """)
                .param("id", requestId)
                .param("now", REVIEWED_AT.atOffset(ZoneOffset.UTC))
                .update();
    }

    private CausalModelReviewExport.Item exported(UUID hypothesisId) {
        return export.latest().stream()
                .filter(item -> item.hypothesisId().equals(hypothesisId))
                .findFirst()
                .orElseThrow();
    }

    private static ModelReviewRequest request(
            UUID decisionId,
            UUID hypothesisId,
            UUID analysisId,
            UUID candidateId,
            UUID sourceId,
            UUID targetId,
            UUID previousReviewId,
            CausalModelTier tier,
            String fingerprintSeed) {
        return new ModelReviewRequest(
                UUID.randomUUID(),
                decisionId,
                hypothesisId,
                analysisId,
                candidateId,
                sourceId,
                targetId,
                previousReviewId,
                fingerprint(fingerprintSeed),
                tier,
                List.of("TEMPORAL_INDETERMINATE"),
                REVIEWED_AT);
    }

    private static CausalModelReview finalReview(
            UUID hypothesisId, UUID candidateId, UUID analysisId, String model, CausalModelReviewOutcome outcome) {
        var adjudication = new FinalAdjudication(
                outcome,
                null,
                FinalAdjudication.EvidenceLevel.HYPOTHESIZED,
                FinalAdjudication.Direction.UNRESOLVED,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                FinalAdjudication.TemporalAssessment.UNRESOLVED,
                List.of(),
                "Kept for this model.");
        return new CausalModelReview(
                UUID.randomUUID(),
                hypothesisId,
                candidateId,
                analysisId,
                null,
                CausalModelTier.TERRA,
                model,
                "adjudication-v7",
                ModelReviewKey.FINAL_SCHEMA,
                fingerprint("f"),
                outcome,
                null,
                0.72,
                List.of("TEMPORAL_INDETERMINATE"),
                List.of("MODEL_REVIEWED"),
                List.of(),
                List.of("evidence-1"),
                "TEMPORAL_CONFIRMED",
                "PARTIALLY_GROUNDED",
                "COMPARABLE",
                "Auditable model result.",
                REVIEWED_AT,
                hypothesisId,
                UUID.randomUUID(),
                adjudication);
    }

    private static CausalModelReview review(
            UUID hypothesisId,
            UUID candidateId,
            UUID analysisId,
            UUID previousReviewId,
            CausalModelTier tier,
            CausalModelReviewOutcome outcome,
            String fingerprintSeed) {
        return new CausalModelReview(
                UUID.randomUUID(),
                hypothesisId,
                candidateId,
                analysisId,
                previousReviewId,
                tier,
                tier.name().toLowerCase() + "-model",
                "adjudication-v2",
                "causal-model-review-v2",
                fingerprint(fingerprintSeed),
                outcome,
                null,
                0.72,
                List.of("TEMPORAL_INDETERMINATE"),
                List.of("MODEL_REVIEWED"),
                List.of(),
                List.of("evidence-1"),
                "TEMPORAL_CONFIRMED",
                "PARTIALLY_GROUNDED",
                "COMPARABLE",
                "Auditable model result.",
                REVIEWED_AT.plusSeconds(tier.ordinal()));
    }

    private static String fingerprint(String seed) {
        return (seed + "0".repeat(64)).substring(0, 64);
    }
}
