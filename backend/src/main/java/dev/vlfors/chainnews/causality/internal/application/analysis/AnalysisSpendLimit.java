package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisSpendReader;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Rolling 24-hour spend cap for paid Luna analysis (REL-36), the counterpart of {@link ModelReviewSpendLimit}.
 * Spend is estimated from the stored tokens of analysis attempts and the configured per-million rates; an attempt
 * in flight is counted once its response is stored. When exhausted no new analysis starts; ingestion, extraction
 * and candidate search continue.
 */
public final class AnalysisSpendLimit {
    public static final Duration WINDOW = Duration.ofHours(24);
    private final CausalAnalysisSpendReader reader;
    private final Double dailyBudgetUsd;
    private final double inputPerMillionUsd;
    private final double outputPerMillionUsd;

    /** @param dailyBudgetUsd {@code null} disables the cap */
    public AnalysisSpendLimit(
            CausalAnalysisSpendReader reader,
            Double dailyBudgetUsd,
            double inputPerMillionUsd,
            double outputPerMillionUsd) {
        this.reader = reader;
        this.dailyBudgetUsd = dailyBudgetUsd;
        if (dailyBudgetUsd != null) {
            Objects.requireNonNull(reader, "reader must not be null when a budget is set");
            if (!Double.isFinite(dailyBudgetUsd) || dailyBudgetUsd <= 0) {
                throw new IllegalArgumentException("daily budget must be positive");
            }
        }
        this.inputPerMillionUsd = inputPerMillionUsd;
        this.outputPerMillionUsd = outputPerMillionUsd;
    }

    public static AnalysisSpendLimit unlimited() {
        return new AnalysisSpendLimit(null, null, 0, 0);
    }

    public boolean exhausted(Instant now) {
        return dailyBudgetUsd != null && spentUsd(now) >= dailyBudgetUsd;
    }

    public double spentUsd(Instant now) {
        if (dailyBudgetUsd == null) return 0;
        var tokens = reader.analysisTokensSince(now.minus(WINDOW));
        return (tokens.inputTokens() * inputPerMillionUsd + tokens.outputTokens() * outputPerMillionUsd) / 1_000_000.0;
    }
}
