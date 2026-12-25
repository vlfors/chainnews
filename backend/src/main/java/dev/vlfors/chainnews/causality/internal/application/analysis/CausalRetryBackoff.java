package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.time.Duration;

final class CausalRetryBackoff {
    private static final int MAX_JOB_EXPONENT = 6;
    private static final int MAX_MODEL_REVIEW_EXPONENT = 10;

    private CausalRetryBackoff() {}

    static Duration forJob(Duration baseDelay, int attempt) {
        return exponentialDelay(baseDelay, attempt, MAX_JOB_EXPONENT);
    }

    static Duration forModelReview(Duration baseDelay, Duration maxDelay, int attempt) {
        var delay = exponentialDelay(baseDelay, attempt, MAX_MODEL_REVIEW_EXPONENT);
        return delay.compareTo(maxDelay) > 0 ? maxDelay : delay;
    }

    private static Duration exponentialDelay(Duration baseDelay, int attempt, int maxExponent) {
        var exponent = Math.min(maxExponent, Math.max(0, attempt - 1));
        return baseDelay.multipliedBy(1L << exponent);
    }
}
