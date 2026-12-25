package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaidReviewAndCostTest {
    @Test
    void aPaidRunRejectsAZeroQuietPeriodUnlessTheDiagnosticOverrideIsSet() {
        assertThatThrownBy(() -> PaidBenchmarkQuietPeriod.require(Duration.ZERO, Duration.ofMinutes(30), false))
                .isInstanceOf(IllegalStateException.class);
        PaidBenchmarkQuietPeriod.require(Duration.ZERO, Duration.ofMinutes(30), true);
        var change = Instant.parse("2026-11-12T12:00:00Z");
        assertThat(PaidBenchmarkQuietPeriod.ready(change, change.plusSeconds(30), Duration.ofMinutes(2), "fp", "fp"))
                .isFalse();
        assertThat(PaidBenchmarkQuietPeriod.ready(
                        change, change.plus(Duration.ofMinutes(2)), Duration.ofMinutes(2), "fp", "fp"))
                .isTrue();
        assertThat(PaidBenchmarkQuietPeriod.ready(
                        change, change.plus(Duration.ofMinutes(3)), Duration.ofMinutes(2), "old", "new"))
                .isFalse();
    }

    @Test
    void oneKeyPaysOnceAndASupersededItemIsNotDispatched() {
        var payers = ConcurrentHashMap.<String>newKeySet();
        var paid = new AtomicInteger();
        var workers = new ArrayList<Thread>();
        for (var index = 0; index < 8; index++) {
            workers.add(Thread.startVirtualThread(() -> {
                if (ReviewDispatch.claim(payers, "same-key")) paid.incrementAndGet();
            }));
        }
        workers.forEach(thread -> {
            try {
                thread.join();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        assertThat(paid).hasValue(1);
        assertThat(ReviewDispatch.decide(true, false)).isEqualTo(ReviewDispatch.Action.SUPERSEDED_BEFORE_DISPATCH);
        assertThat(ReviewDispatch.decide(false, true)).isEqualTo(ReviewDispatch.Action.REUSE);
    }

    @Test
    void localEstimateSurvivesAMissingProviderAccountAndNamesAMissingPrice() {
        var price = new BenchmarkCost.Price(new BigDecimal("3"), new BigDecimal("15"), new BigDecimal("1"));
        var extraction = new BenchmarkCost.PriceKey("openrouter", "openai/gpt-5.6-luna");
        var terra = new BenchmarkCost.PriceKey("groq", "qwen/qwen3.8-27b");
        var calls = List.of(
                new BenchmarkCost.Usage("e1", extraction, "extraction", 3_000_000L, 0L, 2_000_000L, false),
                new BenchmarkCost.Usage("r1", terra, "terra", 100L, 100L, 0L, true));
        var unavailable =
                BenchmarkCost.estimate(calls, Map.of(extraction, price, terra, price), "benchmark-prices-v1", null);
        assertThat(unavailable.costStatus()).isEqualTo(BenchmarkCost.ESTIMATED_PROVIDER_UNAVAILABLE);
        assertThat(unavailable.estimatedUsd()).isEqualByComparingTo("5.000000");
        assertThat(unavailable.estimatedUsdByStage()).containsEntry("terra", BigDecimal.ZERO.setScale(0));
        var missing = BenchmarkCost.estimate(calls, Map.of(terra, price), "benchmark-prices-v1", new BigDecimal("5"));
        assertThat(missing.costStatus()).isEqualTo(BenchmarkCost.COST_UNVERIFIED);
        assertThat(missing.estimatedUsd()).isNull();
        assertThat(missing.missingPrices()).contains("openrouter/openai/gpt-5.6-luna");
        var absentUsage = BenchmarkCost.estimate(
                List.of(new BenchmarkCost.Usage("e2", extraction, "extraction", null, 1L, 0L, false)),
                Map.of(extraction, price),
                "benchmark-prices-v1",
                BigDecimal.ONE);
        assertThat(absentUsage.costStatus()).isEqualTo(BenchmarkCost.COST_UNVERIFIED);
        assertThat(absentUsage.missingUsage()).contains("e2");
        var embeddingKey = new BenchmarkCost.PriceKey("openrouter", "openai/text-embedding-3-small");
        var embedding = BenchmarkCost.estimate(
                List.of(new BenchmarkCost.Usage(
                        "embed", embeddingKey, "embedding", 1_000_000L, null, null, false, false)),
                Map.of(embeddingKey, price),
                "benchmark-prices-v1",
                null);
        assertThat(embedding.costStatus()).isEqualTo(BenchmarkCost.ESTIMATED_PROVIDER_UNAVAILABLE);
        assertThat(embedding.estimatedUsd()).isEqualByComparingTo("3.000000");
        assertThat(embedding.missingUsage()).isEmpty();

        var invalidCached = BenchmarkCost.estimate(
                List.of(new BenchmarkCost.Usage("bad", terra, "terra", 10L, 1L, 11L, false)),
                Map.of(terra, price),
                "benchmark-prices-v1",
                null);
        assertThat(invalidCached.costStatus()).isEqualTo(BenchmarkCost.COST_UNVERIFIED);
        assertThat(invalidCached.missingUsage()).containsExactly("bad");
    }

    @Test
    void providerDeltaMustReconcileWithinFivePercentOrOneCent() {
        var key = new BenchmarkCost.PriceKey("openrouter", "openai/gpt-5.6-luna");
        var price = new BenchmarkCost.Price(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        var usage = List.of(new BenchmarkCost.Usage("call", key, "luna", 1_000_000L, 0L, 0L, false));

        var matched = BenchmarkCost.estimate(usage, Map.of(key, price), "prices", new BigDecimal("1.01"));
        var mismatched = BenchmarkCost.estimate(usage, Map.of(key, price), "prices", new BigDecimal("1.20"));

        assertThat(matched.costStatus()).isEqualTo(BenchmarkCost.ESTIMATED);
        assertThat(mismatched.costStatus()).isEqualTo(BenchmarkCost.COST_UNVERIFIED);
        assertThat(mismatched.estimatedUsd()).isEqualByComparingTo("1.000000");
        assertThat(mismatched.discrepancyUsd()).isEqualByComparingTo("0.200000");
    }

    @Test
    void openRouterAccountDeltaIsComparedOnlyWithOpenRouterCalls() {
        var openRouter = new BenchmarkCost.PriceKey("openrouter", "openai/gpt-5.6-luna");
        var groq = new BenchmarkCost.PriceKey("groq", "qwen/qwen3.8-27b");
        var price = new BenchmarkCost.Price(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        var calls = List.of(
                new BenchmarkCost.Usage("openrouter-call", openRouter, "luna", 1_000_000L, 0L, 0L, false),
                new BenchmarkCost.Usage("groq-call", groq, "terra", 5_000_000L, 0L, 0L, false));

        var report =
                BenchmarkCost.estimate(calls, Map.of(openRouter, price, groq, price), "prices", new BigDecimal("1.00"));

        assertThat(report.costStatus()).isEqualTo(BenchmarkCost.ESTIMATED);
        assertThat(report.estimatedUsd()).isEqualByComparingTo("6.000000");
        assertThat(report.reconciliationProvider()).isEqualTo("openrouter");
        assertThat(report.reconciledEstimatedUsd()).isEqualByComparingTo("1.000000");
        assertThat(report.discrepancyUsd()).isEqualByComparingTo("0.000000");
    }

    @Test
    void aPaidRouteRequiresStrictlyPositiveFrozenPrices() {
        var zero = new BenchmarkCost.Price(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE);
        var terra = new BenchmarkCost.PriceKey("groq", "qwen/qwen3.8-27b");
        assertThatThrownBy(() -> BenchmarkCost.requirePrices(Map.of(terra, zero), List.of(terra)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(terra.id());
    }

    @Test
    void anInputOnlyRouteAllowsZeroOutputAndCachePrices() {
        var embedding = new BenchmarkCost.PriceKey("openrouter", "openai/text-embedding-3-small");
        var price = new BenchmarkCost.Price(new BigDecimal("0.02"), BigDecimal.ZERO, BigDecimal.ZERO);
        var usage =
                new BenchmarkCost.Usage("embedding-call", embedding, "embedding", 1_000_000L, null, null, false, false);

        assertThatCode(() -> BenchmarkCost.requirePrices(Map.of(embedding, price), List.of(embedding)))
                .doesNotThrowAnyException();
        var report = BenchmarkCost.estimate(List.of(usage), Map.of(embedding, price), "prices", null);
        assertThat(report.costStatus()).isEqualTo(BenchmarkCost.ESTIMATED_PROVIDER_UNAVAILABLE);
        assertThat(report.estimatedUsd()).isEqualByComparingTo("0.020000");
        assertThat(report.missingPrices()).isEmpty();
    }

    @Test
    void frozenPricesAreBoundToProviderAndModelInsteadOfStage() {
        var prices = BenchmarkCost.parseFrozenPrices("groq|qwen/model-a|1|2|0.5;openrouter|qwen/model-a|3|4|1");
        var groq = new BenchmarkCost.PriceKey("groq", "qwen/model-a");
        var openrouter = new BenchmarkCost.PriceKey("openrouter", "qwen/model-a");

        assertThat(prices.get(groq).inputPerMillion()).isEqualByComparingTo("1");
        assertThat(prices.get(openrouter).inputPerMillion()).isEqualByComparingTo("3");
        assertThat(BenchmarkCost.printablePrices(prices)).containsOnlyKeys(groq.id(), openrouter.id());
        assertThatThrownBy(() -> BenchmarkCost.parseFrozenPrices("groq|qwen/model-a|1|2|0.5;groq|qwen/model-a|1|2|0.5"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate");
    }

    @Test
    void scriptedAndReusedCallsReconcileToVerifiedZeroWithoutUsageOrPrices() {
        var report = BenchmarkCost.estimate(
                List.of(
                        BenchmarkCost.Usage.nonBillable(
                                "scripted",
                                new BenchmarkCost.PriceKey("scripted", "luna-v1"),
                                "luna",
                                null,
                                null,
                                null,
                                true),
                        new BenchmarkCost.Usage(
                                "reuse",
                                new BenchmarkCost.PriceKey("groq", "qwen/qwen3.8-27b"),
                                "terra",
                                null,
                                null,
                                null,
                                true)),
                Map.of(),
                "offline-scripted-v1",
                null);

        assertThat(report.costStatus()).isEqualTo(BenchmarkCost.VERIFIED_ZERO_EXTERNAL_CALLS);
        assertThat(report.estimatedUsd()).isEqualByComparingTo("0.000000");
        assertThat(report.missingUsage()).isEmpty();
        assertThat(report.missingPrices()).isEmpty();
        assertThat(report.attemptsByOutcome()).containsEntry("SCRIPTED", 1L).containsEntry("REUSED", 1L);
        assertThat(report.freshEntries()).isEqualTo(1L);
        assertThat(report.reusedEntries()).isEqualTo(1L);
    }

    @Test
    void failedAndOutcomeUnknownProviderAttemptsRemainVisibleAndFailClosedWithoutUsage() {
        var route = new BenchmarkCost.PriceKey("openrouter", "openai/gpt-5.6-terra");
        var price = new BenchmarkCost.Price(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        var report = BenchmarkCost.estimate(
                List.of(
                        BenchmarkCost.Usage.failed("failed", route, "terra", null, null, null),
                        BenchmarkCost.Usage.outcomeUnknown("unknown", route, "terra", 10L, 5L, 0L)),
                Map.of(route, price),
                "prices",
                null);

        assertThat(report.costStatus()).isEqualTo(BenchmarkCost.COST_UNVERIFIED);
        assertThat(report.missingUsage()).containsExactly("failed");
        assertThat(report.attemptsByOutcome()).containsEntry("FAILED", 1L).containsEntry("OUTCOME_UNKNOWN", 1L);
        assertThat(report.attemptsByStage()).containsEntry("terra", 2L);
    }
}
