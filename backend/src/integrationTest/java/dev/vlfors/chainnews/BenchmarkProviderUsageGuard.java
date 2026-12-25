package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Makes the provider account-usage endpoint an audited secondary guard instead of a single point of failure.
 * A sustained outage may fall back to the locally observed run cost when frozen tariffs prove that the calls
 * already made still fit below the USD dispatch stop. This keeps the usage endpoint from becoming a paid-run
 * kill switch without introducing a separate token ceiling.
 */
final class BenchmarkProviderUsageGuard {
    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000);
    private static final int MAX_RECORDED_FAILURES = 50;

    private final Probe probe;
    private final Sleeper sleeper;
    private final int maximumAttempts;
    private final Duration retryBase;
    private final Duration retryMaximum;
    private final Duration fallbackRecheckInterval;
    private final Clock clock;
    private final BigDecimal configuredTokenCeilingUsd;
    private final Supplier<BigDecimal> observedRunCostUpperBound;
    private final BigDecimal dispatchStopUsd;
    private final List<Map<String, Object>> recentFailures = new ArrayList<>();
    private long checks;
    private long attempts;
    private long failedAttempts;
    private long recoveredChecks;
    private long localFallbackChecks;
    private long fallbackCooldownSkips;
    private long unsafeUnavailableChecks;
    private Instant nextFallbackRecheck;

    BenchmarkProviderUsageGuard(
            Probe probe,
            Sleeper sleeper,
            int maximumAttempts,
            Duration retryBase,
            Duration retryMaximum,
            BigDecimal configuredTokenCeilingUsd,
            BigDecimal dispatchStopUsd) {
        this(
                probe,
                sleeper,
                maximumAttempts,
                retryBase,
                retryMaximum,
                Duration.ofMinutes(1),
                Clock.systemUTC(),
                configuredTokenCeilingUsd,
                () -> null,
                dispatchStopUsd);
    }

    BenchmarkProviderUsageGuard(
            Probe probe,
            Sleeper sleeper,
            int maximumAttempts,
            Duration retryBase,
            Duration retryMaximum,
            Duration fallbackRecheckInterval,
            Clock clock,
            BigDecimal configuredTokenCeilingUsd,
            BigDecimal dispatchStopUsd) {
        this(
                probe,
                sleeper,
                maximumAttempts,
                retryBase,
                retryMaximum,
                fallbackRecheckInterval,
                clock,
                configuredTokenCeilingUsd,
                () -> null,
                dispatchStopUsd);
    }

    BenchmarkProviderUsageGuard(
            Probe probe,
            Sleeper sleeper,
            int maximumAttempts,
            Duration retryBase,
            Duration retryMaximum,
            Duration fallbackRecheckInterval,
            Clock clock,
            Supplier<BigDecimal> observedRunCostUpperBound,
            BigDecimal dispatchStopUsd) {
        this(
                probe,
                sleeper,
                maximumAttempts,
                retryBase,
                retryMaximum,
                fallbackRecheckInterval,
                clock,
                null,
                observedRunCostUpperBound,
                dispatchStopUsd);
    }

    private BenchmarkProviderUsageGuard(
            Probe probe,
            Sleeper sleeper,
            int maximumAttempts,
            Duration retryBase,
            Duration retryMaximum,
            Duration fallbackRecheckInterval,
            Clock clock,
            BigDecimal configuredTokenCeilingUsd,
            Supplier<BigDecimal> observedRunCostUpperBound,
            BigDecimal dispatchStopUsd) {
        this.probe = Objects.requireNonNull(probe);
        this.sleeper = Objects.requireNonNull(sleeper);
        this.retryBase = Objects.requireNonNull(retryBase);
        this.retryMaximum = Objects.requireNonNull(retryMaximum);
        this.fallbackRecheckInterval = Objects.requireNonNull(fallbackRecheckInterval);
        this.clock = Objects.requireNonNull(clock);
        this.configuredTokenCeilingUsd = configuredTokenCeilingUsd;
        this.observedRunCostUpperBound = Objects.requireNonNull(observedRunCostUpperBound);
        this.dispatchStopUsd = Objects.requireNonNull(dispatchStopUsd);
        if (maximumAttempts <= 0
                || retryBase.isNegative()
                || retryMaximum.isNegative()
                || retryMaximum.compareTo(retryBase) < 0
                || fallbackRecheckInterval.isNegative()
                || fallbackRecheckInterval.isZero()
                || dispatchStopUsd.signum() <= 0) {
            throw new IllegalArgumentException("invalid provider usage guard settings");
        }
        this.maximumAttempts = maximumAttempts;
    }

    synchronized Check check(String purpose) {
        return check(purpose, false);
    }

    synchronized Check check(String purpose, boolean force) {
        if (purpose == null || purpose.isBlank()) throw new IllegalArgumentException("usage check purpose is required");
        checks++;
        var checkedAt = clock.instant();
        if (!force
                && localFallbackAllowed()
                && nextFallbackRecheck != null
                && checkedAt.isBefore(nextFallbackRecheck)) {
            fallbackCooldownSkips++;
            localFallbackChecks++;
            return new Check(Mode.LOCAL_LIMIT_FALLBACK, null, 0, List.of());
        }
        var failures = new ArrayList<Map<String, Object>>();
        var delay = retryBase;
        for (int number = 1; number <= maximumAttempts; number++) {
            attempts++;
            var result = Objects.requireNonNull(probe.read(), "usage probe result must not be null");
            if (result.usageUsd() != null) {
                nextFallbackRecheck = null;
                if (number > 1) recoveredChecks++;
                return new Check(Mode.PROVIDER_REPORTED, result.usageUsd(), number, List.copyOf(failures));
            }
            failedAttempts++;
            var failure = new LinkedHashMap<String, Object>();
            failure.put("at", clock.instant().toString());
            failure.put("purpose", purpose);
            failure.put("attempt", number);
            failure.put("failureCode", result.failureCode());
            failure.put("httpStatus", result.httpStatus() == null ? "n/a" : result.httpStatus());
            failure.put("durationMillis", result.durationMillis());
            var immutable = Map.copyOf(failure);
            failures.add(immutable);
            remember(immutable);
            if (number == maximumAttempts) break;
            try {
                sleeper.sleep(delay);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                var fallbackAllowed = localFallbackAllowed();
                var mode = fallbackAllowed ? Mode.LOCAL_LIMIT_FALLBACK : Mode.UNAVAILABLE_UNSAFE;
                if (fallbackAllowed) {
                    localFallbackChecks++;
                    nextFallbackRecheck = clock.instant().plus(fallbackRecheckInterval);
                } else unsafeUnavailableChecks++;
                return new Check(mode, null, number, List.copyOf(failures));
            }
            delay = doubled(delay, retryMaximum);
        }
        var fallbackAllowed = localFallbackAllowed();
        var mode = fallbackAllowed ? Mode.LOCAL_LIMIT_FALLBACK : Mode.UNAVAILABLE_UNSAFE;
        if (fallbackAllowed) {
            localFallbackChecks++;
            nextFallbackRecheck = clock.instant().plus(fallbackRecheckInterval);
        } else unsafeUnavailableChecks++;
        return new Check(mode, null, maximumAttempts, List.copyOf(failures));
    }

    boolean localFallbackAllowed() {
        if (configuredTokenCeilingUsd != null && configuredTokenCeilingUsd.compareTo(dispatchStopUsd) <= 0) {
            return true;
        }
        var observed = observedRunCostUpperBound.get();
        return observed != null && observed.signum() >= 0 && observed.compareTo(dispatchStopUsd) < 0;
    }

    synchronized Map<String, Object> report() {
        var report = new LinkedHashMap<String, Object>();
        report.put("maximumAttemptsPerCheck", maximumAttempts);
        report.put("retryBase", retryBase.toString());
        report.put("retryMaximum", retryMaximum.toString());
        report.put("fallbackRecheckInterval", fallbackRecheckInterval.toString());
        report.put("configuredTokenCeilingUsd", configuredTokenCeilingUsd);
        report.put("observedRunCostUpperBoundUsd", observedRunCostUpperBound.get());
        report.put("dispatchStopUsd", dispatchStopUsd);
        report.put("localFallbackAllowed", localFallbackAllowed());
        report.put("checks", checks);
        report.put("attempts", attempts);
        report.put("failedAttempts", failedAttempts);
        report.put("recoveredChecks", recoveredChecks);
        report.put("localFallbackChecks", localFallbackChecks);
        report.put("fallbackCooldownSkips", fallbackCooldownSkips);
        report.put("unsafeUnavailableChecks", unsafeUnavailableChecks);
        report.put("recentFailures", List.copyOf(recentFailures));
        return Collections.unmodifiableMap(report);
    }

    static BigDecimal configuredTokenCeilingUsd(
            long maximumInputTokens,
            long maximumOutputTokens,
            Map<BenchmarkCost.PriceKey, BenchmarkCost.Price> prices) {
        if (maximumInputTokens <= 0 || maximumOutputTokens <= 0 || prices == null || prices.isEmpty()) return null;
        return tokenCostUpperBound(maximumInputTokens, maximumOutputTokens, prices);
    }

    static BigDecimal observedTokenCostUpperBound(
            long inputTokens, long outputTokens, Map<BenchmarkCost.PriceKey, BenchmarkCost.Price> prices) {
        if (inputTokens < 0 || outputTokens < 0 || prices == null || prices.isEmpty()) return null;
        return tokenCostUpperBound(inputTokens, outputTokens, prices);
    }

    private static BigDecimal tokenCostUpperBound(
            long inputTokens, long outputTokens, Map<BenchmarkCost.PriceKey, BenchmarkCost.Price> prices) {
        BigDecimal maximumInputRate = null;
        BigDecimal maximumOutputRate = null;
        for (var price : prices.values()) {
            if (price == null
                    || price.inputPerMillion() == null
                    || price.outputPerMillion() == null
                    || price.cachedPerMillion() == null) return null;
            var inputRate = price.inputPerMillion().max(price.cachedPerMillion());
            maximumInputRate = maximumInputRate == null ? inputRate : maximumInputRate.max(inputRate);
            maximumOutputRate = maximumOutputRate == null
                    ? price.outputPerMillion()
                    : maximumOutputRate.max(price.outputPerMillion());
        }
        return tokenCost(inputTokens, maximumInputRate)
                .add(tokenCost(outputTokens, maximumOutputRate))
                .setScale(8, RoundingMode.CEILING);
    }

    private void remember(Map<String, Object> failure) {
        if (recentFailures.size() == MAX_RECORDED_FAILURES) recentFailures.removeFirst();
        recentFailures.add(failure);
    }

    private static Duration doubled(Duration current, Duration maximum) {
        if (current.compareTo(maximum) >= 0) return maximum;
        try {
            var doubled = current.multipliedBy(2);
            return doubled.compareTo(maximum) > 0 ? maximum : doubled;
        } catch (ArithmeticException overflow) {
            return maximum;
        }
    }

    private static BigDecimal tokenCost(long tokens, BigDecimal perMillion) {
        return BigDecimal.valueOf(tokens).multiply(perMillion).divide(ONE_MILLION, 12, RoundingMode.CEILING);
    }

    enum Mode {
        PROVIDER_REPORTED,
        LOCAL_LIMIT_FALLBACK,
        UNAVAILABLE_UNSAFE
    }

    record Check(Mode mode, Double usageUsd, int attempts, List<Map<String, Object>> failures) {
        Check {
            Objects.requireNonNull(mode);
            failures = List.copyOf(failures);
        }

        boolean unavailableUnsafe() {
            return mode == Mode.UNAVAILABLE_UNSAFE;
        }

        Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("mode", mode.name());
            report.put("usageUsd", usageUsd);
            report.put("attempts", attempts);
            report.put("failures", failures);
            return Collections.unmodifiableMap(report);
        }
    }

    record ProbeResult(Double usageUsd, String failureCode, Integer httpStatus, long durationMillis) {
        ProbeResult {
            if (usageUsd != null && (!Double.isFinite(usageUsd) || usageUsd < 0)) {
                throw new IllegalArgumentException("provider usage must be finite and non-negative");
            }
            if (usageUsd == null && (failureCode == null || failureCode.isBlank())) {
                throw new IllegalArgumentException("failed usage probe requires a failure code");
            }
            if (durationMillis < 0) throw new IllegalArgumentException("probe duration must not be negative");
        }

        static ProbeResult success(double usageUsd, long durationMillis) {
            return new ProbeResult(usageUsd, null, null, durationMillis);
        }

        static ProbeResult failure(String code, Integer httpStatus, long durationMillis) {
            return new ProbeResult(null, code, httpStatus, durationMillis);
        }
    }

    @FunctionalInterface
    interface Probe {
        ProbeResult read();
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }
}
