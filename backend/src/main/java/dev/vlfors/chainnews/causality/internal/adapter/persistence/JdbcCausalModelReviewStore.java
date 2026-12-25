package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL implementation of the immutable model-review audit log. */
@Repository
class JdbcCausalModelReviewStore implements CausalModelReviewStore {
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    JdbcCausalModelReviewStore(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<CausalModelReview> find(
            UUID hypothesisId, String inputFingerprint, CausalModelTier tier, String promptVersion) {
        return jdbc.sql("""
                SELECT result::text AS result FROM causal_model_reviews
                WHERE hypothesis_id = :hypothesisId AND input_fingerprint = :inputFingerprint
                  AND model_tier = :tier AND prompt_version = :promptVersion
                  AND review_key IS NULL
                """)
                .param("hypothesisId", hypothesisId)
                .param("inputFingerprint", inputFingerprint)
                .param("tier", tier.name())
                .param("promptVersion", promptVersion)
                .query((row, n) -> objectMapper.readValue(row.getString("result"), CausalModelReview.class))
                .optional();
    }

    @Override
    public Optional<CausalModelReview> findFinal(
            UUID hypothesisId, String model, String schemaVersion, String reviewKey) {
        return jdbc.sql("""
                SELECT result::text AS result FROM causal_model_reviews
                WHERE hypothesis_id = :hypothesisId AND model = :model
                  AND schema_version = :schema AND review_key = :reviewKey
                """)
                .param("hypothesisId", hypothesisId)
                .param("model", model)
                .param("schema", schemaVersion)
                .param("reviewKey", reviewKey)
                .query((row, n) -> objectMapper.readValue(row.getString("result"), CausalModelReview.class))
                .optional();
    }

    @Override
    public Optional<CausalModelReview> findByReviewKey(UUID hypothesisId, CausalModelTier tier, String reviewKey) {
        return jdbc.sql("""
                SELECT review.result::text AS result FROM causal_model_review_keys rk
                JOIN causal_model_reviews review ON review.review_id = rk.review_id
                WHERE rk.hypothesis_id = :hypothesisId AND rk.model_tier = :tier AND rk.review_key = :reviewKey
                  AND review.outcome IN ('LLM_ACCEPT', 'LLM_REJECT', 'LLM_UNRESOLVED')
                ORDER BY review.reviewed_at DESC LIMIT 1
                """)
                .param("hypothesisId", hypothesisId)
                .param("tier", tier.name())
                .param("reviewKey", reviewKey)
                .query((row, n) -> objectMapper.readValue(row.getString("result"), CausalModelReview.class))
                .optional();
    }

    @Override
    public void recordReviewKey(
            UUID reviewId,
            UUID hypothesisId,
            CausalModelTier tier,
            String reviewKey,
            UUID reusedFromReviewId,
            Instant recordedAt) {
        jdbc.sql("""
                INSERT INTO causal_model_review_keys (review_id, hypothesis_id, model_tier, review_key,
                    reused_from_review_id, recorded_at)
                VALUES (:reviewId, :hypothesisId, :tier, :reviewKey, :reusedFrom, :at)
                ON CONFLICT (review_id) DO NOTHING
                """)
                .param("reviewId", reviewId)
                .param("hypothesisId", hypothesisId)
                .param("tier", tier.name())
                .param("reviewKey", reviewKey)
                .param("reusedFrom", reusedFromReviewId)
                .param("at", OffsetDateTime.ofInstant(recordedAt, ZoneOffset.UTC))
                .update();
    }

    @Override
    public boolean claimPayer(
            UUID hypothesisId, CausalModelTier tier, String reviewKey, Instant at, Instant leaseUntil) {
        return jdbc.sql("""
                INSERT INTO causal_model_review_payers (
                    hypothesis_id, model_tier, review_key, claimed_at, lease_until
                ) VALUES (:hypothesisId, :tier, :reviewKey, :at, :until)
                ON CONFLICT (hypothesis_id, model_tier, review_key) DO UPDATE
                    SET claimed_at = EXCLUDED.claimed_at, lease_until = EXCLUDED.lease_until
                WHERE causal_model_review_payers.lease_until <= EXCLUDED.claimed_at
                """)
                        .param("hypothesisId", hypothesisId)
                        .param("tier", tier.name())
                        .param("reviewKey", reviewKey)
                        .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                        .param("until", OffsetDateTime.ofInstant(leaseUntil, ZoneOffset.UTC))
                        .update()
                == 1;
    }

    @Override
    public void releasePayer(UUID hypothesisId, CausalModelTier tier, String reviewKey) {
        jdbc.sql("""
                DELETE FROM causal_model_review_payers
                WHERE hypothesis_id = :hypothesisId AND model_tier = :tier AND review_key = :reviewKey
                """)
                .param("hypothesisId", hypothesisId)
                .param("tier", tier.name())
                .param("reviewKey", reviewKey)
                .update();
    }

    @Override
    public CausalModelReview recordOrLoad(CausalModelReview review, String reviewKey) {
        if (reviewKey == null || reviewKey.isBlank()) return recordWithoutReviewKey(review);
        if (!reviewKey.matches("^[0-9a-f]{64}$")) {
            throw new IllegalArgumentException("reviewKey must be a sha-256 hex value");
        }
        var inserted = insert(review, reviewKey, """
                ON CONFLICT (hypothesis_id, model, schema_version, review_key) WHERE review_key IS NOT NULL DO NOTHING
                """);
        if (inserted) return review;
        return findFinal(review.hypothesisId(), review.model(), review.schemaVersion(), reviewKey)
                .orElseThrow();
    }

    private CausalModelReview recordWithoutReviewKey(CausalModelReview review) {
        var inserted = insert(review, null, """
                ON CONFLICT (hypothesis_id, input_fingerprint, model_tier, prompt_version)
                WHERE review_key IS NULL DO NOTHING
                """);
        if (inserted) return review;
        return find(review.hypothesisId(), review.inputFingerprint(), review.tier(), review.promptVersion())
                .orElseThrow();
    }

    private boolean insert(CausalModelReview review, String reviewKey, String conflict) {
        return jdbc.sql("""
                INSERT INTO causal_model_reviews (
                    review_id, hypothesis_id, candidate_id, analysis_id, previous_review_id, model_tier, model,
                    prompt_version, schema_version, input_fingerprint, outcome, confidence,
                    escalation_reason_codes, decision_reason_codes, hard_block_codes, result, reviewed_at,
                    correlation_id, causation_id, contract_version, evidence_level, direction, review_key
                ) VALUES (
                    :reviewId, :hypothesisId, :candidateId, :analysisId, :previousReviewId, :tier, :model,
                    :promptVersion, :schemaVersion, :inputFingerprint, :outcome, :confidence,
                    CAST(:escalation AS JSONB), CAST(:decision AS JSONB), CAST(:hardBlock AS JSONB),
                    CAST(:result AS JSONB), :reviewedAt, :correlationId, :causationId,
                    :contractVersion, :evidenceLevel, :direction, :reviewKey
                )
                """ + conflict)
                        .param("reviewId", review.reviewId())
                        .param("hypothesisId", review.hypothesisId())
                        .param("candidateId", review.candidateId())
                        .param("analysisId", review.analysisId())
                        .param("previousReviewId", review.previousReviewId())
                        .param("tier", review.tier().name())
                        .param("model", review.model())
                        .param("promptVersion", review.promptVersion())
                        .param("schemaVersion", review.schemaVersion())
                        .param("inputFingerprint", review.inputFingerprint())
                        .param("outcome", review.outcome().name())
                        .param("confidence", review.confidence())
                        .param("escalation", objectMapper.writeValueAsString(review.escalationReasonCodes()))
                        .param("decision", objectMapper.writeValueAsString(review.decisionReasonCodes()))
                        .param("hardBlock", objectMapper.writeValueAsString(review.hardBlockCodes()))
                        .param("result", objectMapper.writeValueAsString(review))
                        .param("correlationId", review.correlationId())
                        .param("causationId", review.causationId())
                        .param(
                                "contractVersion",
                                review.finalAdjudication() == null ? 1 : FinalAdjudication.CONTRACT_VERSION)
                        .param(
                                "evidenceLevel",
                                review.finalAdjudication() == null
                                        ? null
                                        : review.finalAdjudication()
                                                .evidenceLevel()
                                                .name())
                        .param(
                                "direction",
                                review.finalAdjudication() == null
                                        ? null
                                        : review.finalAdjudication().direction().name())
                        .param("reviewKey", reviewKey)
                        .param("reviewedAt", review.reviewedAt().atOffset(ZoneOffset.UTC))
                        .update()
                == 1;
    }
}
