package dev.vlfors.chainnews.llmbudget.internal.application;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public record BudgetManifest(
        long maxArticles,
        Limits total,
        Map<PaidCallStage, Limits> stages,
        Duration duration,
        BigDecimal maxUsd,
        BigDecimal usdSafetyReserve,
        boolean allowUnverifiedCost,
        boolean tokenReservationsEnabled,
        boolean usdOnlyMode,
        boolean globalDailyEnabled,
        Limits globalDaily,
        Map<PriceKey, Price> prices,
        Duration reservationLease,
        BigDecimal reconciliationAbsoluteTolerance,
        BigDecimal reconciliationRelativeTolerance) {
    public BudgetManifest {
        if (maxArticles <= 0) throw new IllegalArgumentException("maxArticles must be positive");
        Objects.requireNonNull(total);
        Objects.requireNonNull(globalDaily);
        stages = Map.copyOf(stages);
        prices = Map.copyOf(prices);
        Objects.requireNonNull(duration);
        Objects.requireNonNull(reservationLease);
        if (duration.isZero() || duration.isNegative() || reservationLease.isZero() || reservationLease.isNegative()) {
            throw new IllegalArgumentException("budget durations must be positive");
        }
        if (stages.keySet().size() != PaidCallStage.values().length) {
            throw new IllegalArgumentException("every paid stage requires a limit");
        }
        if (maxUsd != null && maxUsd.signum() <= 0) throw new IllegalArgumentException("maxUsd must be positive");
        if (usdOnlyMode && maxUsd == null) {
            throw new IllegalArgumentException("USD-only mode requires maxUsd");
        }
        if (usdOnlyMode && globalDailyEnabled) {
            throw new IllegalArgumentException("USD-only mode cannot enable the global daily limits");
        }
        if (usdSafetyReserve.signum() < 0 || maxUsd != null && usdSafetyReserve.compareTo(maxUsd) >= 0) {
            throw new IllegalArgumentException("USD safety reserve must be non-negative and below maxUsd");
        }
        if (reconciliationAbsoluteTolerance.signum() < 0 || reconciliationRelativeTolerance.signum() < 0) {
            throw new IllegalArgumentException("reconciliation tolerances must not be negative");
        }
    }

    public record Limits(
            long maxCalls, long maxInputTokens, long maxOutputTokens, long maxConcurrency, int maxOutputTokensPerCall) {
        public Limits {
            if (maxCalls <= 0
                    || maxInputTokens <= 0
                    || maxOutputTokens < 0
                    || maxConcurrency <= 0
                    || maxOutputTokensPerCall < 0
                    || maxOutputTokensPerCall > maxOutputTokens) {
                throw new IllegalArgumentException("invalid paid budget limits");
            }
        }
    }

    public record PriceKey(String provider, String model) {
        public PriceKey {
            provider = text(provider, "provider").toLowerCase(Locale.ROOT);
            model = text(model, "model");
        }
    }

    public record Price(BigDecimal inputPerMillion, BigDecimal outputPerMillion, BigDecimal cachedInputPerMillion) {
        public Price {
            requireNonNegative(inputPerMillion);
            requireNonNegative(outputPerMillion);
            requireNonNegative(cachedInputPerMillion);
        }

        private static void requireNonNegative(BigDecimal value) {
            if (value == null || value.signum() < 0) throw new IllegalArgumentException("prices must be non-negative");
        }
    }

    private static String text(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }
}
