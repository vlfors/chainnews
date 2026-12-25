package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.Objects;

/** Review verdict plus provider usage needed by the shared Terra/Sol spend guard. */
public record OpenModelAdjudication(
        ModelReviewVerdict verdict,
        Integer inputTokens,
        Integer outputTokens,
        Long cachedInputTokens,
        long latencyMillis) {
    public OpenModelAdjudication {
        Objects.requireNonNull(verdict);
        if (latencyMillis < 0) throw new IllegalArgumentException("latencyMillis must not be negative");
    }
}
