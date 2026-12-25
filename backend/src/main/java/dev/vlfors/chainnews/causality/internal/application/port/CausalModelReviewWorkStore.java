package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.PendingModelReview;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Mutable lease state around immutable review requests. */
public interface CausalModelReviewWorkStore {
    Optional<PendingModelReview> claim(Instant now, Duration lease);

    default Optional<PendingModelReview> claim(Instant now, Duration lease, int terraMaxInflight, int solMaxInflight) {
        return claim(now, lease);
    }

    void complete(UUID requestId, Instant completedAt);

    void completeTechnical(UUID requestId, Instant completedAt, String errorCode, Instant nextRedriveAt);

    void retry(UUID requestId, Instant availableAt, String errorCode);

    boolean redriveTechnical(Instant now, int maxRedriveGenerations);

    /**
     * Records a real provider-dispatch attempt separately from lease/claim attempts.
     * Budget pauses, payer waits and stale-work cleanup must not consume this counter.
     */
    default int beginProviderAttempt(UUID requestId, Instant now) {
        return 1;
    }

    /** Returns a just-created attempt slot when admission proved that no provider dispatch happened. */
    default void cancelProviderAttemptForBudget(UUID requestId, Instant now) {}

    /** Moves the currently claimed item to the recoverable budget-blocked state. */
    default boolean blockClaimForBudget(UUID requestId, Instant now) {
        return false;
    }

    /** Moves ready paid work to a recoverable operational state without claiming or failing it. */
    default int blockForBudget(Instant now) {
        return 0;
    }

    /** Restores budget-blocked work when the spend window has capacity again. */
    default int resumeBudgetBlocked(Instant now) {
        return 0;
    }

    /**
     * Makes completed requests that ended with {@code errorCode} and have no redrive scheduled due at {@code at},
     * skipping those already at the generation cap.
     *
     * @param requestId one request, or {@code null} for the oldest {@code limit} ones
     * @return number of requests scheduled
     */
    int scheduleRedrive(String errorCode, UUID requestId, Instant at, int limit, int maxRedriveGenerations);
}
