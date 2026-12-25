package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * REL-81: USD from persisted token counts and prices frozen before the run.
 * A missing price or a missing usage is never stored as zero. A reused review costs nothing.
 */
public final class BenchmarkCost {
    private static final String RECONCILIATION_PROVIDER = "openrouter";
    private static final BigDecimal RECONCILIATION_ABSOLUTE_TOLERANCE_USD = new BigDecimal("0.01");
    private static final BigDecimal RECONCILIATION_RELATIVE_TOLERANCE = new BigDecimal("0.05");
    public static final String ESTIMATED = "ESTIMATED";
    public static final String ESTIMATED_PROVIDER_UNAVAILABLE = "ESTIMATED_PROVIDER_UNAVAILABLE";
    public static final String COST_UNVERIFIED = "COST_UNVERIFIED";
    public static final String VERIFIED_ZERO_EXTERNAL_CALLS = "VERIFIED_ZERO_EXTERNAL_CALLS";

    private BenchmarkCost() {}

    public record Price(BigDecimal inputPerMillion, BigDecimal outputPerMillion, BigDecimal cachedPerMillion) {}

    /** Provider-attempt outcome, kept separate from whether the attempt was billable. */
    public enum AttemptOutcome {
        COMPLETED,
        FAILED,
        OUTCOME_UNKNOWN,
        SCRIPTED,
        REUSED
    }

    /** A frozen tariff belongs to one physical provider/model pair, never to a logical pipeline stage. */
    public record PriceKey(String provider, String model) {
        public PriceKey {
            provider = requireText(provider, "provider");
            model = requireText(model, "model");
        }

        public String id() {
            return provider + "/" + model;
        }
    }

    /**
     * {@code outputMetered} is false for a stage whose contract has no output or cached meter,
     * such as an embedding. Those nulls are not missing usage.
     */
    public record Usage(
            String callId,
            PriceKey priceKey,
            String stage,
            Long inputTokens,
            Long outputTokens,
            Long cachedInputTokens,
            boolean reused,
            boolean outputMetered,
            boolean billable,
            AttemptOutcome outcome) {
        public Usage(
                String callId,
                PriceKey priceKey,
                String stage,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens,
                boolean reused) {
            this(
                    callId,
                    priceKey,
                    stage,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    reused,
                    true,
                    true,
                    reused ? AttemptOutcome.REUSED : AttemptOutcome.COMPLETED);
        }

        public Usage(
                String callId,
                PriceKey priceKey,
                String stage,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens,
                boolean reused,
                boolean outputMetered) {
            this(
                    callId,
                    priceKey,
                    stage,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    reused,
                    outputMetered,
                    true,
                    reused ? AttemptOutcome.REUSED : AttemptOutcome.COMPLETED);
        }

        public Usage(
                String callId,
                PriceKey priceKey,
                String stage,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens,
                boolean reused,
                boolean outputMetered,
                boolean billable) {
            this(
                    callId,
                    priceKey,
                    stage,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    reused,
                    outputMetered,
                    billable,
                    reused ? AttemptOutcome.REUSED : billable ? AttemptOutcome.COMPLETED : AttemptOutcome.SCRIPTED);
        }

        public Usage {
            callId = requireText(callId, "callId");
            stage = requireText(stage, "stage");
            if (priceKey == null || outcome == null) throw new IllegalArgumentException("usage identity is required");
            if (reused != (outcome == AttemptOutcome.REUSED)) {
                throw new IllegalArgumentException("reused usage must have REUSED outcome");
            }
            if (!billable && outcome != AttemptOutcome.SCRIPTED && outcome != AttemptOutcome.REUSED) {
                throw new IllegalArgumentException("non-billable usage must be SCRIPTED or REUSED");
            }
        }

        public static Usage nonBillable(
                String callId,
                PriceKey priceKey,
                String stage,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens,
                boolean outputMetered) {
            return new Usage(
                    callId,
                    priceKey,
                    stage,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    false,
                    outputMetered,
                    false,
                    AttemptOutcome.SCRIPTED);
        }

        public static Usage failed(
                String callId,
                PriceKey priceKey,
                String stage,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens) {
            return new Usage(
                    callId,
                    priceKey,
                    stage,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    false,
                    true,
                    true,
                    AttemptOutcome.FAILED);
        }

        public static Usage outcomeUnknown(
                String callId,
                PriceKey priceKey,
                String stage,
                Long inputTokens,
                Long outputTokens,
                Long cachedInputTokens) {
            return new Usage(
                    callId,
                    priceKey,
                    stage,
                    inputTokens,
                    outputTokens,
                    cachedInputTokens,
                    false,
                    true,
                    true,
                    AttemptOutcome.OUTCOME_UNKNOWN);
        }
    }

    public record Report(
            String costStatus,
            String pricingVersion,
            BigDecimal estimatedUsd,
            BigDecimal providerDeltaUsd,
            String reconciliationProvider,
            BigDecimal reconciledEstimatedUsd,
            BigDecimal reconciliationToleranceUsd,
            BigDecimal discrepancyUsd,
            List<String> missingUsage,
            List<String> missingPrices,
            Map<String, BigDecimal> estimatedUsdByStage,
            Map<String, Long> attemptsByStage,
            Map<String, Long> attemptsByOutcome,
            long freshEntries,
            long reusedEntries) {}

    /** Parses the immutable run input: {@code provider|model|input|output|cached;...}. */
    public static Map<PriceKey, Price> parseFrozenPrices(String manifest) {
        var result = new LinkedHashMap<PriceKey, Price>();
        if (manifest == null || manifest.isBlank()) return Map.of();
        for (var entry : manifest.split(";")) {
            var fields = entry.strip().split("\\|", -1);
            if (fields.length != 5) {
                throw new IllegalArgumentException(
                        "invalid frozen price entry; expected provider|model|input|output|cached");
            }
            var key = new PriceKey(fields[0], fields[1]);
            var price = new Price(decimal(fields[2], key), decimal(fields[3], key), decimal(fields[4], key));
            if (result.putIfAbsent(key, price) != null) {
                throw new IllegalArgumentException("duplicate frozen price: " + key.id());
            }
        }
        return Map.copyOf(result);
    }

    public static Map<String, Price> printablePrices(Map<PriceKey, Price> prices) {
        var result = new LinkedHashMap<String, Price>();
        prices.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(PriceKey::id)))
                .forEach(entry -> result.put(entry.getKey().id(), entry.getValue()));
        return Map.copyOf(result);
    }

    /** Fails before any provider call when a route that this run can pay has no frozen price. */
    public static void requirePrices(Map<PriceKey, Price> prices, List<PriceKey> routes) {
        var missing = routes.stream()
                .filter(route -> {
                    var price = prices.get(route);
                    return price == null
                            || price.inputPerMillion() == null
                            || price.outputPerMillion() == null
                            || price.cachedPerMillion() == null
                            || price.inputPerMillion().signum() <= 0
                            || price.outputPerMillion().signum() < 0
                            || price.cachedPerMillion().signum() < 0;
                })
                .map(PriceKey::id)
                .toList();
        if (!missing.isEmpty()) throw new IllegalStateException("frozen prices are missing: " + missing);
    }

    public static Report estimate(
            List<Usage> calls, Map<PriceKey, Price> prices, String pricingVersion, BigDecimal providerDeltaUsd) {
        var missingUsage = new ArrayList<String>();
        var missingPrices = new LinkedHashSet<String>();
        var byStage = new LinkedHashMap<String, BigDecimal>();
        var attemptsByStage = new LinkedHashMap<String, Long>();
        var attemptsByOutcome = new LinkedHashMap<String, Long>();
        var total = BigDecimal.ZERO;
        var reconciledTotal = BigDecimal.ZERO;
        var billableCalls = 0;
        var reusedEntries = 0L;
        for (var call : calls) {
            attemptsByStage.merge(call.stage(), 1L, Long::sum);
            attemptsByOutcome.merge(call.outcome().name(), 1L, Long::sum);
            if (call.reused() || !call.billable()) {
                if (call.reused()) reusedEntries++;
                byStage.merge(call.stage(), BigDecimal.ZERO, BigDecimal::add);
                continue;
            }
            billableCalls++;
            var outputMissing =
                    call.outputMetered() && (call.outputTokens() == null || call.cachedInputTokens() == null);
            var cachedExceedsInput = call.cachedInputTokens() != null
                    && call.inputTokens() != null
                    && call.cachedInputTokens() > call.inputTokens();
            if (call.inputTokens() == null || outputMissing || cachedExceedsInput) {
                missingUsage.add(call.callId());
                continue;
            }
            var price = prices.get(call.priceKey());
            if (price == null
                    || price.inputPerMillion() == null
                    || price.outputPerMillion() == null
                    || price.cachedPerMillion() == null
                    || price.inputPerMillion().signum() <= 0
                    || price.outputPerMillion().signum() < 0
                    || price.cachedPerMillion().signum() < 0) {
                missingPrices.add(call.priceKey().id());
                continue;
            }
            var outputTokens = call.outputMetered() ? call.outputTokens() : 0L;
            var cachedTokens = call.outputMetered() ? call.cachedInputTokens() : 0L;
            var uncachedInputTokens = call.inputTokens() - cachedTokens;
            var cost = tokens(uncachedInputTokens, price.inputPerMillion())
                    .add(tokens(outputTokens, price.outputPerMillion()))
                    .add(tokens(cachedTokens, price.cachedPerMillion()));
            total = total.add(cost);
            if (RECONCILIATION_PROVIDER.equalsIgnoreCase(call.priceKey().provider())) {
                reconciledTotal = reconciledTotal.add(cost);
            }
            byStage.merge(call.stage(), cost, BigDecimal::add);
        }
        total = total.setScale(6, RoundingMode.HALF_UP);
        reconciledTotal = reconciledTotal.setScale(6, RoundingMode.HALF_UP);
        var structurallyUnverified = !missingUsage.isEmpty() || !missingPrices.isEmpty();
        var discrepancy = providerDeltaUsd == null || structurallyUnverified
                ? null
                : providerDeltaUsd.subtract(reconciledTotal).setScale(6, RoundingMode.HALF_UP);
        var tolerance = providerDeltaUsd == null
                ? null
                : RECONCILIATION_ABSOLUTE_TOLERANCE_USD
                        .max(providerDeltaUsd.abs().multiply(RECONCILIATION_RELATIVE_TOLERANCE))
                        .setScale(6, RoundingMode.HALF_UP);
        var reconciliationFailed = discrepancy != null && discrepancy.abs().compareTo(tolerance) > 0;
        var status = structurallyUnverified || reconciliationFailed
                ? COST_UNVERIFIED
                : billableCalls == 0
                        ? VERIFIED_ZERO_EXTERNAL_CALLS
                        : providerDeltaUsd == null ? ESTIMATED_PROVIDER_UNAVAILABLE : ESTIMATED;
        return new Report(
                status,
                pricingVersion,
                structurallyUnverified ? null : total,
                providerDeltaUsd,
                RECONCILIATION_PROVIDER,
                structurallyUnverified ? null : reconciledTotal,
                tolerance,
                discrepancy,
                List.copyOf(missingUsage),
                List.copyOf(missingPrices),
                Map.copyOf(byStage),
                Map.copyOf(attemptsByStage),
                Map.copyOf(attemptsByOutcome),
                calls.size() - reusedEntries,
                reusedEntries);
    }

    private static BigDecimal tokens(long count, BigDecimal perMillion) {
        return perMillion
                .multiply(BigDecimal.valueOf(count))
                .divide(BigDecimal.valueOf(1_000_000), 8, RoundingMode.HALF_UP);
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.strip();
    }

    private static BigDecimal decimal(String value, PriceKey key) {
        try {
            return new BigDecimal(requireText(value, "price"));
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("invalid frozen price for " + key.id(), failure);
        }
    }
}
