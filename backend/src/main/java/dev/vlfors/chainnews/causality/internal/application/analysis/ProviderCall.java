package dev.vlfors.chainnews.causality.internal.application.analysis;

/** Audit metadata of one provider call; {@code rawResponse} is kept only in bounded technical audit. */
public record ProviderCall(
        String provider,
        String model,
        ModelRoute route,
        Integer inputTokens,
        Integer outputTokens,
        Long cachedInputTokens,
        long latencyMillis,
        String finishReason,
        String requestFingerprint,
        String responseFingerprint,
        boolean repaired,
        String rawResponse) {}
