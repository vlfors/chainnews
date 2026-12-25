package dev.vlfors.chainnews.llmbudget.admission;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Secret-free operational view of the current paid run. */
public record PaidRunSnapshot(
        UUID runId,
        String label,
        String status,
        Instant startedAt,
        Instant deadlineAt,
        Instant stoppedAt,
        String stoppedBy,
        long maxArticles,
        long articles,
        long maxCalls,
        long admittedCalls,
        long settledCalls,
        long maxInputTokens,
        long maxOutputTokens,
        long maxConcurrency,
        long reservedInputTokens,
        long reservedOutputTokens,
        long settledInputTokens,
        long settledOutputTokens,
        long inflightCalls,
        BigDecimal maxUsd,
        BigDecimal usdSafetyReserve,
        BigDecimal reservedUsd,
        BigDecimal settledUsd,
        BigDecimal providerUsd,
        BigDecimal reconciliationDifferenceUsd,
        BigDecimal reconciliationDifferencePercent,
        String costStatus,
        String stopReason,
        boolean globalDailyEnabled,
        Map<String, StageUsage> stages,
        Map<String, PriceSnapshot> prices) {
    public PaidRunSnapshot {
        stages = Map.copyOf(stages);
        prices = Map.copyOf(prices);
    }

    public record StageUsage(
            long maxCalls,
            long maxInputTokens,
            long maxOutputTokens,
            long maxConcurrency,
            int maxOutputTokensPerCall,
            long admittedCalls,
            long settledCalls,
            long reservedInputTokens,
            long reservedOutputTokens,
            long settledInputTokens,
            long settledOutputTokens,
            long inflightCalls,
            BigDecimal reservedUsd,
            BigDecimal settledUsd) {}

    public record PriceSnapshot(
            String currency,
            String source,
            Instant observedAt,
            BigDecimal inputPerMillion,
            BigDecimal outputPerMillion,
            BigDecimal cachedInputPerMillion) {}
}
