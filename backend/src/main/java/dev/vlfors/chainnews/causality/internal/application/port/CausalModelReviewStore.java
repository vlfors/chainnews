package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelReview;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Append-only audit store for model adjudication; duplicate tier/input writes are no-ops. */
public interface CausalModelReviewStore {
    /** Previously persisted result of this exact adjudication input, if a worker is recovering publication. */
    Optional<CausalModelReview> find(
            UUID hypothesisId, String inputFingerprint, CausalModelTier tier, String promptVersion);

    /**
     * Final-verdict identity. A different model, schema or review key is a different review, even when the
     * prompt and input fingerprint are unchanged.
     */
    default Optional<CausalModelReview> findFinal(
            UUID hypothesisId, String model, String schemaVersion, String reviewKey) {
        return Optional.empty();
    }

    /** Returns the newly written or already existing idempotent review id. */
    default UUID record(CausalModelReview review) {
        return recordOrLoad(review, null).reviewId();
    }

    /** Final-verdict write. The conflict identity is hypothesis, model, schema and review key. */
    default UUID record(CausalModelReview review, String reviewKey) {
        return recordOrLoad(review, reviewKey).reviewId();
    }

    /** Records a review or returns the existing stored payload on an identity conflict. */
    CausalModelReview recordOrLoad(CausalModelReview review, String reviewKey);

    /** REL-61: the latest model verdict (not a technical block) of this hypothesis and tier with this pair key. */
    default Optional<CausalModelReview> findByReviewKey(UUID hypothesisId, CausalModelTier tier, String reviewKey) {
        return Optional.empty();
    }

    /** REL-61: stores the pair key of a recorded review; {@code reusedFromReviewId} marks a reused verdict. */
    default void recordReviewKey(
            UUID reviewId,
            UUID hypothesisId,
            CausalModelTier tier,
            String reviewKey,
            UUID reusedFromReviewId,
            Instant recordedAt) {}

    /** REL-80: false when another worker holds an unexpired lease for this review key. */
    default boolean claimPayer(UUID hypothesisId, CausalModelTier tier, String reviewKey, Instant at) {
        return claimPayer(hypothesisId, tier, reviewKey, at, at.plus(Duration.ofMinutes(5)));
    }

    /**
     * Claims the key until {@code leaseUntil}. An expired lease can be taken over so a crash after
     * the claim does not block the key forever.
     */
    default boolean claimPayer(
            UUID hypothesisId, CausalModelTier tier, String reviewKey, Instant at, Instant leaseUntil) {
        return true;
    }

    default void releasePayer(UUID hypothesisId, CausalModelTier tier, String reviewKey) {}
}
