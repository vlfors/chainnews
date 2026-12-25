package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPropositionSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenAssessmentVerification;
import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenModelReviewWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider.Pair;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelRoute;
import dev.vlfors.chainnews.causality.internal.application.analysis.ModelReviewVerdict;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenModelAdjudication;
import dev.vlfors.chainnews.causality.internal.application.analysis.OpenPendingModelReview;
import dev.vlfors.chainnews.causality.internal.application.analysis.ProviderCall;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        properties = {"chainnews.causality.enabled=false", "chainnews.causality.extracted-claim-settle-delay=PT2S"})
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CausalOpenHypothesisPersistenceIT {
    @Autowired
    private CausalHypothesisLedger ledger;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private OpenHypothesisWorkStore workStore;

    @Autowired
    private OpenModelReviewWorkStore reviewStore;

    @Autowired
    private CausalModelReviewCallStore reviewCalls;

    @Autowired
    private OpenCausalDecisionReader openDecisions;

    @Autowired
    private CausalAnalysisStore canonicalWork;

    @Test
    void onlyTheCurrentAdmissibleOpenDirectionOwnsCanonicalWork() {
        var id = UUID.randomUUID();
        var a = endpoint(UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("owner-a"));
        var b = endpoint(UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("owner-b"));
        var forward = new Pair(a.eventId(), b.eventId());
        var reverse = new Pair(b.eventId(), a.eventId());
        var now = Instant.now();
        var weak =
                CausalHypothesisSnapshot.capture(id, 1, a, b, proposition(), "SEMANTIC", Set.of("SEMANTIC"), Set.of());
        ledger.register(weak, now);
        jdbc.sql("""
                INSERT INTO causal_open_candidate_intake(candidate_id,binding_id,proposition_id,status,
                    source_endpoint,target_endpoint,evaluation_fingerprint,lifecycle_version,discovery_channel,
                    processing_state,correlation_id,causation_id,updated_at,hypothesis_id,completed_at)
                VALUES (:id,:binding,:proposition,'ACTIVE','{}','{}',:fingerprint,1,'SEMANTIC',
                    'REGISTERED',:id,:id,now(),:id,now())
                """)
                .param("id", id)
                .param("binding", UUID.randomUUID())
                .param("proposition", UUID.randomUUID())
                .param("fingerprint", weak.materialFingerprint())
                .update();
        assertThat(canonicalWork.openOwnedPairs(List.of(forward, reverse))).isEmpty();
        ledger.register(
                CausalHypothesisSnapshot.capture(
                        id,
                        2,
                        a,
                        b,
                        proposition(),
                        "SEMANTIC",
                        Set.of("SEMANTIC", "EXPLICIT_PROPOSITION"),
                        Set.of(UUID.randomUUID())),
                now.plusSeconds(1));
        assertThat(canonicalWork.openOwnedPairs(List.of(forward, reverse))).containsExactly(forward);
        jdbc.sql("UPDATE causal_open_candidate_intake SET status='RETIRED' WHERE candidate_id=:id")
                .param("id", id)
                .update();
        assertThat(canonicalWork.openOwnedPairs(List.of(forward, reverse))).isEmpty();
    }

    @Test
    void paidWindowPauseDoesNotConsumeOpenAnalysisAttemptsAndCanResume() {
        jdbc.sql("DELETE FROM causal_open_hypothesis_work").update();
        var hypothesisId = UUID.randomUUID();
        var snapshot = hypothesis(
                hypothesisId,
                1,
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        UUID.randomUUID(),
                        fp("pause-source-" + hypothesisId)),
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        UUID.randomUUID(),
                        fp("pause-target-" + hypothesisId)),
                proposition(),
                Set.of("SEMANTIC"));
        var now = Instant.now();
        ledger.register(snapshot, now);

        assertThat(workStore.blockReady("NO_ACTIVE_PAID_RUN", now)).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT status || ':' || attempt_count || ':' || last_error_code
                FROM causal_open_hypothesis_work WHERE hypothesis_id=:id
                """).param("id", hypothesisId).query(String.class).single())
                .isEqualTo("BUDGET_BLOCKED:0:NO_ACTIVE_PAID_RUN");
        assertThat(workStore.claim(now.plusSeconds(1), Duration.ofMinutes(10))).isEmpty();

        assertThat(workStore.resumeBudgetBlocked(now.plusSeconds(1))).isEqualTo(1);
        var resumed =
                workStore.claim(now.plusSeconds(1), Duration.ofMinutes(10)).orElseThrow();
        assertThat(resumed.attemptCount()).isEqualTo(1);
    }

    @Test
    void failedOpenReviewPersistsSafeContractStageAndDetail() {
        var hypothesisId = UUID.randomUUID();
        var snapshot = hypothesis(
                hypothesisId,
                1,
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        UUID.randomUUID(),
                        fp("diagnostic-source-" + hypothesisId)),
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        UUID.randomUUID(),
                        fp("diagnostic-target-" + hypothesisId)),
                proposition(),
                Set.of("SEMANTIC"));
        ledger.register(snapshot, Instant.now());
        var analysisId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_assessments(
                    analysis_id,hypothesis_id,hypothesis_version,paid_work_key,input_fingerprint,
                    assessment,provider_call,completed_at)
                VALUES (:analysis,:hypothesis,1,:paid,:input,'{}','{}',now())
                """)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .param("paid", fp("diagnostic-paid-" + hypothesisId))
                .param("input", fp("diagnostic-input-" + hypothesisId))
                .update();
        var reviewId = UUID.randomUUID();
        var token = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO causal_open_model_review_work(
                    review_id,analysis_id,hypothesis_id,hypothesis_version,tier,status,attempt_count,
                    available_at,claimed_until,claim_token,registered_at)
                VALUES (:review,:analysis,:hypothesis,1,'TERRA','CLAIMED',1,now(),now()+interval '10 minutes',
                    :token,now())
                """)
                .param("review", reviewId)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .param("token", token)
                .update();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.copyOf(List.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint())));
        var verification = OpenAssessmentVerification.capture(
                "UNDETERMINED", true, true, false, "CONCLUSION_NOT_SUPPORTED", List.of("CONCLUSION_NOT_SUPPORTED"));
        var review = new OpenPendingModelReview(
                reviewId,
                analysisId,
                CausalModelTier.TERRA,
                1,
                token,
                dossier,
                CausalAssessment.missingGroundedContext(),
                verification,
                null,
                true);

        reviewStore.fail(
                review,
                "CAUSALITYCONTRACTEXCEPTION",
                "CAUSALITY_CONTRACT",
                "open review requires final adjudication contract",
                Instant.now(),
                Duration.ZERO,
                1);

        assertThat(jdbc.sql("""
                SELECT status || ':' || last_error_code || ':' || last_error_stage || ':' || last_error_detail
                FROM causal_open_model_review_work WHERE review_id=:id
                """).param("id", reviewId).query(String.class).single())
                .isEqualTo("FAILED:CAUSALITYCONTRACTEXCEPTION:CAUSALITY_CONTRACT:"
                        + "open review requires final adjudication contract");
    }

    @Test
    void benchmarkTechnicalReportMapsFailedOpenReviewToItsEndpointPair() {
        var hypothesisId = UUID.randomUUID();
        var sourceEndpointId = UUID.randomUUID();
        var targetEventId = UUID.randomUUID();
        var snapshot = hypothesis(
                hypothesisId,
                1,
                endpoint(
                        sourceEndpointId,
                        1,
                        CausalEndpointSnapshot.Kind.MENTION,
                        null,
                        fp("report-source-" + hypothesisId)),
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        targetEventId,
                        fp("report-target-" + hypothesisId)),
                proposition(),
                Set.of("EXPLICIT_PROPOSITION"));
        ledger.register(snapshot, Instant.now());
        var analysisId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO causal_open_hypothesis_assessments(
                    analysis_id,hypothesis_id,hypothesis_version,paid_work_key,input_fingerprint,
                    assessment,provider_call,completed_at)
                VALUES (:analysis,:hypothesis,1,:paid,:input,'{}','{}',now())
                """)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .param("paid", fp("report-paid-" + hypothesisId))
                .param("input", fp("report-input-" + hypothesisId))
                .update();
        var reviewId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO causal_open_model_review_work(
                    review_id,analysis_id,hypothesis_id,hypothesis_version,tier,status,attempt_count,
                    available_at,last_error_code,registered_at)
                VALUES (:review,:analysis,:hypothesis,1,'TERRA','FAILED',3,now(),
                    'CAUSALITYCONTRACTEXCEPTION',now())
                """)
                .param("review", reviewId)
                .param("analysis", analysisId)
                .param("hypothesis", hypothesisId)
                .update();

        var report = BenchmarkTechnicalCompletion.read(jdbc);
        var pair = "mention:" + sourceEndpointId + ">" + targetEventId;

        @SuppressWarnings("unchecked")
        var affectedPairs = (List<String>) report.get("affectedPairs");
        assertThat(affectedPairs).contains(pair);
        @SuppressWarnings("unchecked")
        var failures = (List<Map<String, Object>>) report.get("affectedTechnicalFailures");
        assertThat(failures).anySatisfy(failure -> {
            assertThat(failure)
                    .containsEntry("stage", "REVIEW")
                    .containsEntry("code", "CAUSALITYCONTRACTEXCEPTION")
                    .containsEntry("tier", "TERRA")
                    .containsEntry("referenceId", reviewId.toString())
                    .containsEntry("sourceEndpoint", "mention:" + sourceEndpointId)
                    .containsEntry("targetEndpoint", targetEventId.toString());
        });
    }

    @Test
    void leasesAndRecoversOpenHypothesisWorkBeforeCompletingIt() {
        jdbc.sql("DELETE FROM causal_open_hypothesis_work").update();
        var hypothesisId = UUID.randomUUID();
        var snapshot = hypothesis(
                hypothesisId,
                1,
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        UUID.randomUUID(),
                        fp("lease-source-" + hypothesisId)),
                endpoint(
                        UUID.randomUUID(),
                        1,
                        CausalEndpointSnapshot.Kind.EVENT,
                        UUID.randomUUID(),
                        fp("lease-target-" + hypothesisId)),
                proposition(),
                Set.of("EXPLICIT_PROPOSITION"));
        var registeredAt = Instant.now();
        ledger.register(snapshot, registeredAt);
        jdbc.sql("""
                INSERT INTO causal_open_candidate_intake(candidate_id,binding_id,proposition_id,status,
                    source_endpoint,target_endpoint,evaluation_fingerprint,lifecycle_version,discovery_channel,
                    processing_state,correlation_id,causation_id,updated_at,hypothesis_id,completed_at)
                VALUES (:id,:binding,:proposition,'ACTIVE','{}','{}',:fingerprint,1,'EXPLICIT_PROPOSITION',
                    'REGISTERED',:correlation,:causation,now(),:id,now())
                """)
                .param("id", hypothesisId)
                .param("binding", UUID.randomUUID())
                .param("proposition", UUID.randomUUID())
                .param("fingerprint", fp("candidate-" + hypothesisId))
                .param("correlation", UUID.randomUUID())
                .param("causation", UUID.randomUUID())
                .update();

        var first = workStore
                .claim(registeredAt.plusSeconds(3), Duration.ofMinutes(10))
                .orElseThrow();
        assertThat(first.hypothesisId()).isEqualTo(hypothesisId);
        assertThat(workStore.claim(Instant.now(), Duration.ofMinutes(10))).isEmpty();
        jdbc.sql("""
                UPDATE causal_open_hypothesis_work SET claimed_until=now() - interval '1 second'
                WHERE hypothesis_id=:id
                """).param("id", hypothesisId).update();
        var recovered = workStore.claim(Instant.now(), Duration.ofMinutes(10)).orElseThrow();
        assertThat(recovered.attemptCount()).isEqualTo(2);
        assertThat(recovered.claimToken()).isNotEqualTo(first.claimToken());

        var call = new ProviderCall(
                "scripted",
                "test",
                ModelRoute.STANDARD,
                1,
                1,
                0L,
                1,
                "stop",
                fp("request-" + hypothesisId),
                fp("response-" + hypothesisId),
                false,
                "{}");
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                snapshot,
                Set.copyOf(List.of(
                        snapshot.source().evidence().getFirst().provenanceFingerprint(),
                        snapshot.target().evidence().getFirst().provenanceFingerprint())));
        var verification = OpenAssessmentVerification.capture(
                "UNDETERMINED", true, true, false, "CONCLUSION_NOT_SUPPORTED", List.of("CONCLUSION_NOT_SUPPORTED"));
        workStore.completeAnalysis(
                recovered,
                analysisId,
                fp("input-" + hypothesisId),
                CausalAssessment.missingGroundedContext(),
                call,
                dossier,
                verification,
                Instant.now());
        assertThat(jdbc.sql("""
                SELECT status || ':' || completion_code FROM causal_open_hypothesis_work WHERE hypothesis_id=:id
                """).param("id", hypothesisId).query(String.class).single())
                .isEqualTo("COMPLETED:ANALYZED");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_assessments WHERE hypothesis_id=:id
                """).param("id", hypothesisId).query(Long.class).single())
                .isEqualTo(1L);
        var terra = reviewStore.claim(Instant.now(), Duration.ofMinutes(10)).orElseThrow();
        assertThat(terra.analysisId()).isEqualTo(analysisId);
        assertThat(terra.dossier().materialFingerprint()).isEqualTo(dossier.materialFingerprint());
        assertThat(terra.dossier().hypothesis().source().kind()).isEqualTo(CausalEndpointSnapshot.Kind.EVENT);
        var finalVerdict = new FinalAdjudication(
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                FinalAdjudication.EvidenceLevel.HYPOTHESIZED,
                FinalAdjudication.Direction.UNRESOLVED,
                List.of(dossier.evidenceCatalog().getLast().evidenceId()),
                List.of(dossier.evidenceCatalog().getLast().evidenceId()),
                List.of(),
                List.of(),
                List.of(),
                FinalAdjudication.TemporalAssessment.UNRESOLVED,
                List.of(),
                "No sufficient causal support.");
        var terraVerdict = new ModelReviewVerdict(
                CausalModelReviewOutcome.LLM_REJECT,
                null,
                0.7,
                List.of("CORRELATION_ONLY"),
                List.of(dossier.evidenceCatalog().getFirst().evidenceId()),
                "ordered",
                "unsupported",
                "alternatives remain",
                "No sufficient causal support.",
                finalVerdict);
        reviewStore.complete(
                terra, new OpenModelAdjudication(terraVerdict, 100, 20, 0L, 15), true, null, Instant.now());
        var sol = reviewStore.claim(Instant.now(), Duration.ofMinutes(10)).orElseThrow();
        assertThat(sol.previousReview()).isEqualTo(terraVerdict);
        var decision = new OpenModelReviewWorkStore.OpenDecision("LLM_REJECT", null, false, "CONCLUSION_NOT_SUPPORTED");
        reviewStore.complete(
                sol, new OpenModelAdjudication(terraVerdict, 120, 25, 0L, 18), false, decision, Instant.now());
        assertThat(jdbc.sql("SELECT authoritative_tier FROM causal_open_decisions WHERE analysis_id=:id")
                        .param("id", analysisId)
                        .query(String.class)
                        .single())
                .isEqualTo("SOL");
        assertThat(openDecisions.find(analysisId)).hasValueSatisfying(found -> {
            assertThat(found.current()).isTrue();
            assertThat(found.dossier().materialFingerprint()).isEqualTo(dossier.materialFingerprint());
            assertThat(found.adjudication().reviewId()).isEqualTo(sol.reviewId());
        });
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type='OPEN_CAUSAL_DECISION' AND aggregate_id=:id
                  AND event_type='causal-open-decision.completed'
                """).param("id", analysisId).query(Long.class).single())
                .isEqualTo(1L);
        assertThat(reviewCalls.tokensSince(Instant.now().minus(Duration.ofMinutes(5))))
                .anySatisfy(tokens -> {
                    assertThat(tokens.tier()).isEqualTo(CausalModelTier.TERRA);
                    assertThat(tokens.inputTokens()).isGreaterThanOrEqualTo(100);
                })
                .anySatisfy(tokens -> {
                    assertThat(tokens.tier()).isEqualTo(CausalModelTier.SOL);
                    assertThat(tokens.inputTokens()).isGreaterThanOrEqualTo(120);
                });

        var unknownId = UUID.randomUUID();
        var unknownRegisteredAt = Instant.now();
        ledger.register(
                hypothesis(
                        unknownId,
                        1,
                        endpoint(
                                UUID.randomUUID(),
                                1,
                                CausalEndpointSnapshot.Kind.EVENT,
                                UUID.randomUUID(),
                                fp("unknown-source-" + unknownId)),
                        endpoint(
                                UUID.randomUUID(),
                                1,
                                CausalEndpointSnapshot.Kind.EVENT,
                                UUID.randomUUID(),
                                fp("unknown-target-" + unknownId)),
                        proposition(),
                        Set.of("EXPLICIT_PROPOSITION")),
                unknownRegisteredAt);
        insertRegisteredIntake(unknownId);
        var dispatched = workStore
                .claim(unknownRegisteredAt.plusSeconds(3), Duration.ofMinutes(10))
                .orElseThrow();
        workStore.markProviderDispatched(dispatched, Instant.now());
        jdbc.sql("""
                UPDATE causal_open_hypothesis_work SET claimed_until=now() - interval '1 second'
                WHERE hypothesis_id=:id
                """).param("id", unknownId).update();
        assertThat(workStore.claim(Instant.now(), Duration.ofMinutes(10))).isEmpty();
        assertThat(jdbc.sql("""
                SELECT status || ':' || last_error_code FROM causal_open_hypothesis_work WHERE hypothesis_id=:id
                """).param("id", unknownId).query(String.class).single())
                .isEqualTo("FAILED:PROVIDER_OUTCOME_UNKNOWN");

        var reboundSource = endpoint(
                snapshot.source().endpointId(),
                2,
                CausalEndpointSnapshot.Kind.EVENT,
                snapshot.source().eventId(),
                fp("materially-rebound-source-" + hypothesisId));
        var rebound = hypothesis(
                hypothesisId,
                2,
                reboundSource,
                snapshot.target(),
                snapshot.proposition(),
                Set.of("EXPLICIT_PROPOSITION", "SEMANTIC"));
        assertThat(ledger.register(rebound, Instant.now()).outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REPLAY);

        assertThat(openDecisions.find(analysisId)).hasValueSatisfying(historical -> {
            assertThat(historical.current()).isFalse();
            assertThat(historical.dossier().materialFingerprint()).isEqualTo(dossier.materialFingerprint());
        });
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_assessments
                WHERE hypothesis_id=:id AND analysis_id=:analysis
                """)
                        .param("id", hypothesisId)
                        .param("analysis", analysisId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_work
                WHERE hypothesis_id=:id AND action='ANALYZE' AND paid_work_key=:key
                """)
                        .param("id", hypothesisId)
                        .param("key", rebound.paidWorkKey())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    private void insertRegisteredIntake(UUID hypothesisId) {
        jdbc.sql("""
                INSERT INTO causal_open_candidate_intake(candidate_id,binding_id,proposition_id,status,
                    source_endpoint,target_endpoint,evaluation_fingerprint,lifecycle_version,discovery_channel,
                    processing_state,correlation_id,causation_id,updated_at,hypothesis_id,completed_at)
                VALUES (:id,:binding,:proposition,'ACTIVE','{}','{}',:fingerprint,1,'EXPLICIT_PROPOSITION',
                    'REGISTERED',:correlation,:causation,now(),:id,now())
                """)
                .param("id", hypothesisId)
                .param("binding", UUID.randomUUID())
                .param("proposition", UUID.randomUUID())
                .param("fingerprint", fp("candidate-" + hypothesisId))
                .param("correlation", UUID.randomUUID())
                .param("causation", UUID.randomUUID())
                .update();
    }

    @Test
    void persistsTechnicalPromotionSeparatelyWhileReusingMaterialAssessment() {
        var hypothesisId = UUID.randomUUID();
        var target = endpoint(
                UUID.randomUUID(), 2, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("market-decline"));
        var mention = endpoint(UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.MENTION, null, fp("etf-outflow"));
        var promoted =
                endpoint(UUID.randomUUID(), 9, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("etf-outflow"));
        var proposition = proposition();
        var first = hypothesis(hypothesisId, 1, mention, target, proposition, Set.of("CLAIM"));
        var second = hypothesis(hypothesisId, 2, promoted, target, proposition, Set.of("CLAIM", "EMBEDDING"));

        assertThat(ledger.register(first, Instant.parse("2026-11-16T10:00:00Z")).outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_NEW);
        assertThat(ledger.register(second, Instant.parse("2026-11-16T10:01:00Z"))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REUSE);

        assertThat(mention.materialFingerprint()).isEqualTo(promoted.materialFingerprint());
        assertThat(mention.snapshotFingerprint()).isNotEqualTo(promoted.snapshotFingerprint());
        assertThat(endpointSnapshots(mention.materialFingerprint())).isEqualTo(2);
        assertThat(ledger.current(hypothesisId)).contains(second);
        assertThat(channels(hypothesisId)).containsExactlyInAnyOrder("CLAIM", "EMBEDDING");
        assertThat(work(hypothesisId, "ANALYZE")).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT hypothesis_version FROM causal_open_hypothesis_work
                WHERE hypothesis_id=:id AND action='ANALYZE'
                """).param("id", hypothesisId).query(Long.class).single())
                .isEqualTo(2L);

        assertThat(ledger.register(second, Instant.parse("2026-11-16T10:02:00Z"))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.DUPLICATE);
        assertThat(versions(hypothesisId)).isEqualTo(2);
    }

    @Test
    void extractedClaimWorkWaitsForCanonicalEndpointPromotion() {
        jdbc.sql("DELETE FROM causal_open_hypothesis_work").update();
        var hypothesisId = UUID.randomUUID();
        var target = endpoint(
                UUID.randomUUID(),
                2,
                CausalEndpointSnapshot.Kind.EVENT,
                UUID.randomUUID(),
                fp("claimed-market-decline"));
        var mention =
                endpoint(UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.MENTION, null, fp("claimed-etf-outflow"));
        var promoted = endpoint(
                UUID.randomUUID(), 9, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("claimed-etf-outflow"));
        var proposition = proposition();
        var now = Instant.now();
        ledger.register(hypothesis(hypothesisId, 1, mention, target, proposition, Set.of("CLAIM")), now);
        assertThat(work(hypothesisId, "ANALYZE")).isZero();

        assertThat(ledger.register(
                                hypothesis(
                                        hypothesisId, 2, promoted, target, proposition, Set.of("CLAIM", "EMBEDDING")),
                                now.plusSeconds(2))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REUSE);
        insertRegisteredIntake(hypothesisId);
        assertThat(workStore.claim(now.plusSeconds(3), Duration.ofMinutes(10))).isEmpty();
        var claimed =
                workStore.claim(now.plusSeconds(5), Duration.ofMinutes(10)).orElseThrow();
        assertThat(claimed.hypothesisVersion()).isEqualTo(2L);
        assertThat(claimed.snapshot().source().kind()).isEqualTo(CausalEndpointSnapshot.Kind.EVENT);
        assertThat(workStore.executable(claimed)).isTrue();
    }

    @Test
    void extractedClaimWorkCoalescesCanonicalEventRebinding() {
        jdbc.sql("DELETE FROM causal_open_hypothesis_work").update();
        var hypothesisId = UUID.randomUUID();
        var endpointId = UUID.randomUUID();
        var firstEventId = UUID.randomUUID();
        var finalEventId = UUID.randomUUID();
        var target = endpoint(
                UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("coalesce-target"));
        var first = endpoint(endpointId, 1, CausalEndpointSnapshot.Kind.EVENT, firstEventId, fp("coalesce-source"));
        var rebound = endpoint(endpointId, 2, CausalEndpointSnapshot.Kind.EVENT, finalEventId, fp("coalesce-source"));
        var proposition = proposition();
        var now = Instant.now();

        ledger.register(hypothesis(hypothesisId, 1, first, target, proposition, Set.of("CLAIM")), now);
        insertRegisteredIntake(hypothesisId);
        assertThat(workStore.claim(now.plusSeconds(1), Duration.ofMinutes(10))).isEmpty();

        assertThat(ledger.register(
                                hypothesis(hypothesisId, 2, rebound, target, proposition, Set.of("CLAIM")),
                                now.plusSeconds(1))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REUSE);
        assertThat(workStore.claim(now.plusSeconds(2), Duration.ofMinutes(10))).isEmpty();
        var claimed =
                workStore.claim(now.plusSeconds(4), Duration.ofMinutes(10)).orElseThrow();

        assertThat(claimed.hypothesisVersion()).isEqualTo(2L);
        assertThat(claimed.snapshot().source().eventId()).isEqualTo(finalEventId);
        assertThat(workStore.executable(claimed)).isTrue();
    }

    @Test
    void providerCompletionForSupersededExtractedClaimRequeuesCurrentSnapshot() {
        jdbc.sql("DELETE FROM causal_open_hypothesis_work").update();
        var hypothesisId = UUID.randomUUID();
        var endpointId = UUID.randomUUID();
        var target = endpoint(
                UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("inflight-target"));
        var first =
                endpoint(endpointId, 1, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("inflight-source"));
        var finalEventId = UUID.randomUUID();
        var rebound = endpoint(endpointId, 2, CausalEndpointSnapshot.Kind.EVENT, finalEventId, fp("inflight-source"));
        var proposition = proposition();
        var now = Instant.now();
        var firstSnapshot = hypothesis(hypothesisId, 1, first, target, proposition, Set.of("CLAIM"));
        ledger.register(firstSnapshot, now);
        insertRegisteredIntake(hypothesisId);
        var claimed =
                workStore.claim(now.plusSeconds(3), Duration.ofMinutes(10)).orElseThrow();
        workStore.markProviderDispatched(claimed, now.plusSeconds(3));

        assertThat(ledger.register(
                                hypothesis(hypothesisId, 2, rebound, target, proposition, Set.of("CLAIM")),
                                now.plusSeconds(4))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REUSE);
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                claimed.snapshot(),
                Set.of(claimed.snapshot().source().evidence().getFirst().provenanceFingerprint()));
        var call = new ProviderCall(
                "scripted",
                "test",
                ModelRoute.STANDARD,
                1,
                1,
                0L,
                1,
                "stop",
                fp("inflight-request"),
                fp("inflight-response"),
                false,
                "{}");
        var verification = OpenAssessmentVerification.capture(
                "UNDETERMINED", true, true, false, "CONCLUSION_NOT_SUPPORTED", List.of("CONCLUSION_NOT_SUPPORTED"));

        workStore.completeAnalysis(
                claimed,
                analysisId,
                fp("inflight-input"),
                CausalAssessment.missingGroundedContext(),
                call,
                dossier,
                verification,
                now.plusSeconds(5));

        assertThat(jdbc.sql("SELECT count(*) FROM causal_open_hypothesis_assessments WHERE analysis_id=:id")
                        .param("id", analysisId)
                        .query(Long.class)
                        .single())
                .isZero();
        var current =
                workStore.claim(now.plusSeconds(6), Duration.ofMinutes(10)).orElseThrow();
        assertThat(current.hypothesisVersion()).isEqualTo(2L);
        assertThat(current.snapshot().source().eventId()).isEqualTo(finalEventId);
        assertThat(workStore.executable(current)).isTrue();
    }

    @Test
    void semanticRebindingReplaysAndSelfCollapseRequiresReconciliation() {
        var hypothesisId = UUID.randomUUID();
        var sourceEventId = UUID.randomUUID();
        var targetEventId = UUID.randomUUID();
        var source = endpoint(UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.EVENT, sourceEventId, fp("fund-a"));
        var target =
                endpoint(UUID.randomUUID(), 2, CausalEndpointSnapshot.Kind.EVENT, targetEventId, fp("market-decline"));
        var rebound = endpoint(UUID.randomUUID(), 3, CausalEndpointSnapshot.Kind.EVENT, sourceEventId, fp("fund-b"));
        var collapsedTarget =
                endpoint(UUID.randomUUID(), 4, CausalEndpointSnapshot.Kind.EVENT, sourceEventId, fp("market-decline"));
        var proposition = proposition();

        ledger.register(
                hypothesis(hypothesisId, 1, source, target, proposition, Set.of("SEARCH")),
                Instant.parse("2026-11-16T11:00:00Z"));
        assertThat(ledger.register(
                                hypothesis(hypothesisId, 2, rebound, target, proposition, Set.of("SEARCH")),
                                Instant.parse("2026-11-16T11:01:00Z"))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.REGISTERED_REPLAY);
        var collapsed = hypothesis(hypothesisId, 3, rebound, collapsedTarget, proposition, Set.of("SEARCH"));
        assertThat(ledger.register(collapsed, Instant.parse("2026-11-16T11:02:00Z"))
                        .outcome())
                .isEqualTo(CausalHypothesisLedger.Outcome.RECONCILE_SELF_PAIR);
        assertThat(ledger.current(hypothesisId)).contains(collapsed);
        assertThat(work(hypothesisId, "ANALYZE")).isEqualTo(2);
        assertThat(work(hypothesisId, "RECONCILE")).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox_events
                WHERE aggregate_type='CAUSAL_OPEN_HYPOTHESIS' AND aggregate_id=:id
                  AND event_type='causal-open-hypothesis.invalidated'
                """).param("id", hypothesisId).query(Long.class).single())
                .isEqualTo(2);
    }

    @Test
    void rejectsVersionRegressionAndDifferentPayloadForAnExistingVersion() {
        var hypothesisId = UUID.randomUUID();
        var source = endpoint(UUID.randomUUID(), 1, CausalEndpointSnapshot.Kind.MENTION, null, fp("source"));
        var target = endpoint(UUID.randomUUID(), 2, CausalEndpointSnapshot.Kind.EVENT, UUID.randomUUID(), fp("target"));
        var first = hypothesis(hypothesisId, 1, source, target, proposition(), Set.of("SEARCH"));
        ledger.register(first, Instant.parse("2026-11-16T12:00:00Z"));

        var conflicting = hypothesis(hypothesisId, 1, source, target, proposition(), Set.of("CLAIM"));
        assertThatThrownBy(() -> ledger.register(conflicting, Instant.parse("2026-11-16T12:01:00Z")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same hypothesis version");
    }

    private long endpointSnapshots(String materialFingerprint) {
        return jdbc.sql("SELECT count(*) FROM causal_endpoint_snapshots WHERE material_fingerprint=:fingerprint")
                .param("fingerprint", materialFingerprint)
                .query(Long.class)
                .single();
    }

    private long versions(UUID hypothesisId) {
        return jdbc.sql("SELECT count(*) FROM causal_open_hypothesis_versions WHERE hypothesis_id=:id")
                .param("id", hypothesisId)
                .query(Long.class)
                .single();
    }

    private List<String> channels(UUID hypothesisId) {
        return jdbc.sql("SELECT channel FROM causal_open_hypothesis_channels WHERE hypothesis_id=:id")
                .param("id", hypothesisId)
                .query(String.class)
                .list();
    }

    private long work(UUID hypothesisId, String action) {
        return jdbc.sql("""
                SELECT count(*) FROM causal_open_hypothesis_work
                WHERE hypothesis_id=:id AND action=:action
                """)
                .param("id", hypothesisId)
                .param("action", action)
                .query(Long.class)
                .single();
    }

    private static CausalHypothesisSnapshot hypothesis(
            UUID id,
            long version,
            CausalEndpointSnapshot source,
            CausalEndpointSnapshot target,
            CausalPropositionSnapshot proposition,
            Set<String> channels) {
        return CausalHypothesisSnapshot.capture(
                id, version, source, target, proposition, "SEARCH", channels, Set.of(UUID.randomUUID()));
    }

    private static CausalPropositionSnapshot proposition() {
        return CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "ETF outflows contributed to selling pressure");
    }

    private static CausalEndpointSnapshot endpoint(
            UUID endpointId, int revision, CausalEndpointSnapshot.Kind kind, UUID eventId, String bindingMeaning) {
        return CausalEndpointSnapshot.capture(
                endpointId,
                kind,
                List.of(UUID.randomUUID()),
                eventId,
                revision,
                fp("source-content"),
                bindingMeaning,
                "ETF_NET_OUTFLOW",
                "Ethereum ETFs recorded net outflows",
                "OCCURRED",
                List.of(new CausalEndpointSnapshot.Participant(
                        "ASSET", "Ethereum ETFs", UUID.randomUUID(), "RESOLVED", fp("ethereum-etfs"))),
                new CausalEndpointSnapshot.Time(
                        "Monday", Instant.parse("2026-10-01T00:00:00Z"), null, "DAY", fp("2026-10-01")),
                List.of(new CausalEndpointSnapshot.Evidence(
                        new UUID(0, 500), "P001", "Ethereum ETFs recorded net outflows", fp("evidence"))),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", revision, fp("mention-material"))));
    }

    private static String fp(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
