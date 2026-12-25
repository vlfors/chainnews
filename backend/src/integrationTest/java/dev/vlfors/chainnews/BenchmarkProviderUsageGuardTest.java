package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class BenchmarkProviderUsageGuardTest {
    @Test
    void transientFailureIsRetriedWithIncreasingDelay() {
        var responses = new ArrayDeque<>(List.of(
                BenchmarkProviderUsageGuard.ProbeResult.failure("HTTP_503", 503, 4),
                BenchmarkProviderUsageGuard.ProbeResult.failure("HttpTimeoutException", null, 10_000),
                BenchmarkProviderUsageGuard.ProbeResult.success(12.5, 8)));
        var delays = new ArrayList<Duration>();
        var guard = new BenchmarkProviderUsageGuard(
                responses::removeFirst,
                delays::add,
                5,
                Duration.ofSeconds(1),
                Duration.ofSeconds(8),
                new BigDecimal("0.72"),
                new BigDecimal("0.98"));

        var result = guard.check("FINAL_PATH_LUNA");

        assertThat(result.mode()).isEqualTo(BenchmarkProviderUsageGuard.Mode.PROVIDER_REPORTED);
        assertThat(result.usageUsd()).isEqualTo(12.5);
        assertThat(result.attempts()).isEqualTo(3);
        assertThat(delays).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));
        assertThat(guard.report())
                .containsEntry("failedAttempts", 2L)
                .containsEntry("recoveredChecks", 1L)
                .containsEntry("localFallbackChecks", 0L);
    }

    @Test
    void sustainedOutageUsesLocalHardLimitsWhenTheirWorstConfiguredCostFits() {
        var guard = new BenchmarkProviderUsageGuard(
                () -> BenchmarkProviderUsageGuard.ProbeResult.failure("HTTP_503", 503, 1),
                duration -> {},
                3,
                Duration.ZERO,
                Duration.ZERO,
                new BigDecimal("0.72"),
                new BigDecimal("0.73"));

        var result = guard.check("WAIT");

        assertThat(result.mode()).isEqualTo(BenchmarkProviderUsageGuard.Mode.LOCAL_LIMIT_FALLBACK);
        assertThat(result.unavailableUnsafe()).isFalse();
        assertThat(guard.report()).containsEntry("localFallbackAllowed", true).containsEntry("localFallbackChecks", 1L);

        var skipped = guard.check("NEXT_CALL");
        assertThat(skipped.mode()).isEqualTo(BenchmarkProviderUsageGuard.Mode.LOCAL_LIMIT_FALLBACK);
        assertThat(skipped.attempts()).isZero();
        assertThat(guard.report()).containsEntry("fallbackCooldownSkips", 1L);

        var finalReconciliation = guard.check("RUN_FINISH", true);
        assertThat(finalReconciliation.attempts()).isEqualTo(3);
    }

    @Test
    void sustainedOutageStillFailsClosedWhenTokenCeilingsCouldExceedTheUsdStop() {
        var guard = new BenchmarkProviderUsageGuard(
                () -> BenchmarkProviderUsageGuard.ProbeResult.failure("HTTP_503", 503, 1),
                duration -> {},
                2,
                Duration.ZERO,
                Duration.ZERO,
                new BigDecimal("0.74"),
                new BigDecimal("0.73"));

        var result = guard.check("WAIT");

        assertThat(result.mode()).isEqualTo(BenchmarkProviderUsageGuard.Mode.UNAVAILABLE_UNSAFE);
        assertThat(result.unavailableUnsafe()).isTrue();
        assertThat(guard.report())
                .containsEntry("localFallbackAllowed", false)
                .containsEntry("unsafeUnavailableChecks", 1L);
    }

    @Test
    void sustainedOutageUsesObservedCostWithoutCreatingATokenCeiling() {
        var observed = new AtomicReference<>(new BigDecimal("0.72"));
        var guard = new BenchmarkProviderUsageGuard(
                () -> BenchmarkProviderUsageGuard.ProbeResult.failure("HTTP_503", 503, 1),
                duration -> {},
                2,
                Duration.ZERO,
                Duration.ZERO,
                Duration.ofMinutes(1),
                Clock.systemUTC(),
                observed::get,
                new BigDecimal("3.00"));

        assertThat(guard.check("WAIT").mode()).isEqualTo(BenchmarkProviderUsageGuard.Mode.LOCAL_LIMIT_FALLBACK);

        observed.set(new BigDecimal("3.00"));

        assertThat(guard.check("NEXT_CALL").mode()).isEqualTo(BenchmarkProviderUsageGuard.Mode.UNAVAILABLE_UNSAFE);
    }

    @Test
    void configuredTokenCostUsesTheHighestFrozenInputCachedAndOutputRates() {
        var prices = Map.of(
                new BenchmarkCost.PriceKey("openrouter", "chat"),
                new BenchmarkCost.Price(new BigDecimal("0.20"), new BigDecimal("1.20"), new BigDecimal("0.02")),
                new BenchmarkCost.PriceKey("openrouter", "embedding"),
                new BenchmarkCost.Price(new BigDecimal("0.02"), new BigDecimal("0.02"), new BigDecimal("0.30")));

        assertThat(BenchmarkProviderUsageGuard.configuredTokenCeilingUsd(1_500_000, 350_000, prices))
                .isEqualByComparingTo("0.87000000");
        assertThat(BenchmarkProviderUsageGuard.observedTokenCostUpperBound(0, 0, prices))
                .isEqualByComparingTo("0.00000000");
    }
}
