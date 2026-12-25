package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisSpendReader;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

class AnalysisSpendLimitTest {
    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");

    @Test
    void unlimitedIsNeverExhausted() {
        assertThat(AnalysisSpendLimit.unlimited().exhausted(NOW)).isFalse();
        assertThat(AnalysisSpendLimit.unlimited().spentUsd(NOW)).isZero();
    }

    @Test
    void estimatesLunaSpendOverTheRolling24HourWindow() {
        var since = new ArrayList<Instant>();
        CausalAnalysisSpendReader reader = from -> {
            since.add(from);
            return new CausalAnalysisSpendReader.AnalysisTokens(2_000_000, 500_000);
        };
        var limit = new AnalysisSpendLimit(reader, 5.0, 0.5, 2.0);

        // 2M * 0.5 + 0.5M * 2.0 = 2.0
        assertThat(limit.spentUsd(NOW)).isCloseTo(2.0, within(1e-9));
        assertThat(since).containsExactly(NOW.minus(AnalysisSpendLimit.WINDOW));
        assertThat(limit.exhausted(NOW)).isFalse();
        assertThat(new AnalysisSpendLimit(reader, 2.0, 0.5, 2.0).exhausted(NOW))
                .as("reaching the cap")
                .isTrue();
    }

    @Test
    void rejectsNonPositiveBudget() {
        CausalAnalysisSpendReader reader = from -> new CausalAnalysisSpendReader.AnalysisTokens(0, 0);
        for (var budget : List.of(0.0, -1.0, Double.NaN)) {
            assertThatIllegalArgumentException().isThrownBy(() -> new AnalysisSpendLimit(reader, budget, 1, 1));
        }
    }
}
