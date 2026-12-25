package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore.TierTokens;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

class ModelReviewSpendLimitTest {
    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

    @Test
    void unlimitedNeverQueriesSpendAndIsNeverExhausted() {
        assertThat(ModelReviewSpendLimit.unlimited().exhausted(NOW)).isFalse();
    }

    @Test
    void estimatesSpendPerTierOverTheRolling24HourWindow() {
        var calls = new Calls(List.of(
                new TierTokens(CausalModelTier.TERRA, 2_000_000, 100_000),
                new TierTokens(CausalModelTier.SOL, 100_000, 10_000)));
        var limit = new ModelReviewSpendLimit(calls, 10.0, 0.25, 2.0, 1.25, 10.0);

        // Terra 2M*0.25 + 0.1M*2 = 0.70; Sol 0.1M*1.25 + 0.01M*10 = 0.225
        assertThat(limit.spentUsd(NOW)).isCloseTo(0.925, within(1e-9));
        assertThat(calls.since).containsExactly(NOW.minus(ModelReviewSpendLimit.WINDOW));
        assertThat(limit.exhausted(NOW)).isFalse();
    }

    @Test
    void reachingTheBudgetExhaustsIt() {
        var calls = new Calls(List.of(new TierTokens(CausalModelTier.TERRA, 4_000_000, 0)));

        assertThat(new ModelReviewSpendLimit(calls, 1.0, 0.25, 2.0, 1.25, 10.0).exhausted(NOW))
                .isTrue();
        assertThat(new ModelReviewSpendLimit(calls, 1.01, 0.25, 2.0, 1.25, 10.0).exhausted(NOW))
                .isFalse();
    }

    @Test
    void rejectsNonPositiveBudget() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ModelReviewSpendLimit(new Calls(List.of()), 0.0, 1, 1, 1, 1));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ModelReviewSpendLimit(new Calls(List.of()), Double.NaN, 1, 1, 1, 1));
    }

    private static final class Calls implements CausalModelReviewCallStore {
        private final List<TierTokens> tokens;
        private final List<Instant> since = new ArrayList<>();

        Calls(List<TierTokens> tokens) {
            this.tokens = tokens;
        }

        @Override
        public List<TierTokens> tokensSince(Instant since) {
            this.since.add(since);
            return tokens;
        }

        @Override
        public Call begin(ModelReviewRequest request, String promptVersion, String model, Instant startedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void complete(
                ModelReviewRequest request,
                String promptVersion,
                String response,
                Integer inputTokens,
                Integer outputTokens,
                Long cachedInputTokens,
                long latencyMillis,
                Instant completedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void failed(ModelReviewRequest request, String promptVersion, String errorCode, Instant failedAt) {
            throw new UnsupportedOperationException();
        }
    }
}
