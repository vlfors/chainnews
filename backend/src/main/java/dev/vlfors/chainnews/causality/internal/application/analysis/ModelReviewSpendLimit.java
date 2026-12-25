package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Rolling 24-hour spend cap for paid Terra/Sol calls. Spend is estimated from the tokens of completed calls and
 * the configured per-million rates; a call in flight is counted once its response is stored.
 */
public final class ModelReviewSpendLimit {
    public static final Duration WINDOW = Duration.ofHours(24);

    private final CausalModelReviewCallStore calls;
    private final Double dailyBudgetUsd;
    private final double terraInput;
    private final double terraOutput;
    private final double solInput;
    private final double solOutput;

    /** @param dailyBudgetUsd {@code null} disables the cap */
    public ModelReviewSpendLimit(
            CausalModelReviewCallStore calls,
            Double dailyBudgetUsd,
            double terraInputPerMillionUsd,
            double terraOutputPerMillionUsd,
            double solInputPerMillionUsd,
            double solOutputPerMillionUsd) {
        this.calls = calls;
        this.dailyBudgetUsd = dailyBudgetUsd;
        if (dailyBudgetUsd != null) {
            Objects.requireNonNull(calls, "calls must not be null when a budget is set");
            if (!Double.isFinite(dailyBudgetUsd) || dailyBudgetUsd <= 0) {
                throw new IllegalArgumentException("daily budget must be positive");
            }
        }
        this.terraInput = terraInputPerMillionUsd;
        this.terraOutput = terraOutputPerMillionUsd;
        this.solInput = solInputPerMillionUsd;
        this.solOutput = solOutputPerMillionUsd;
    }

    public static ModelReviewSpendLimit unlimited() {
        return new ModelReviewSpendLimit(null, null, 0, 0, 0, 0);
    }

    public boolean exhausted(Instant now) {
        return dailyBudgetUsd != null && spentUsd(now) >= dailyBudgetUsd;
    }

    public double spentUsd(Instant now) {
        if (dailyBudgetUsd == null) return 0;
        return calls.tokensSince(now.minus(WINDOW)).stream()
                .mapToDouble(tokens -> {
                    var terra = tokens.tier() == CausalModelTier.TERRA;
                    return (tokens.inputTokens() * (terra ? terraInput : solInput)
                                    + tokens.outputTokens() * (terra ? terraOutput : solOutput))
                            / 1_000_000.0;
                })
                .sum();
    }
}
