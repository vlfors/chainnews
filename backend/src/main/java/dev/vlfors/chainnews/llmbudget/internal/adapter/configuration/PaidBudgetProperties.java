package dev.vlfors.chainnews.llmbudget.internal.adapter.configuration;

import dev.vlfors.chainnews.llmbudget.admission.PaidCallStage;
import dev.vlfors.chainnews.llmbudget.internal.application.BudgetManifest;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@ConfigurationProperties("chainnews.paid-budget")
public record PaidBudgetProperties(
        Boolean enabled,
        Boolean adminEnabled,
        Boolean autoStartDaily,
        Boolean globalDailyEnabled,
        Boolean allowUnverifiedCost,
        Boolean tokenReservationsEnabled,
        Boolean usdOnlyMode,
        String zoneId,
        Duration runDuration,
        Duration reservationLease,
        Long maxArticles,
        Long maxCalls,
        Long maxInputTokens,
        Long maxOutputTokens,
        Long maxConcurrency,
        BigDecimal maxUsd,
        BigDecimal usdSafetyReserve,
        Long globalDailyMaxCalls,
        Long globalDailyMaxInputTokens,
        Long globalDailyMaxOutputTokens,
        Long globalDailyMaxConcurrency,
        Map<String, Long> stageMaxCalls,
        Map<String, Long> stageMaxInputTokens,
        Map<String, Long> stageMaxOutputTokens,
        Map<String, Long> stageMaxConcurrency,
        Map<String, Integer> stageMaxOutputTokensPerCall,
        String frozenPrices,
        BigDecimal reconciliationAbsoluteTolerance,
        BigDecimal reconciliationRelativeTolerance) {
    public PaidBudgetProperties {
        enabled = enabled != null && enabled;
        adminEnabled = adminEnabled != null && adminEnabled;
        autoStartDaily = autoStartDaily != null && autoStartDaily;
        globalDailyEnabled = globalDailyEnabled != null && globalDailyEnabled;
        allowUnverifiedCost = allowUnverifiedCost != null && allowUnverifiedCost;
        tokenReservationsEnabled = tokenReservationsEnabled != null && tokenReservationsEnabled;
        usdOnlyMode = usdOnlyMode != null && usdOnlyMode;
        zoneId = zoneId == null || zoneId.isBlank() ? "UTC" : zoneId.strip();
        runDuration = runDuration == null ? Duration.ofMinutes(45) : runDuration;
        reservationLease = reservationLease == null ? Duration.ofMinutes(5) : reservationLease;
        maxArticles = value(maxArticles, 24);
        maxCalls = value(maxCalls, 270);
        maxInputTokens = value(maxInputTokens, 3_000_000);
        maxOutputTokens = value(maxOutputTokens, 700_000);
        maxConcurrency = value(maxConcurrency, 1);
        usdSafetyReserve = usdSafetyReserve == null ? new BigDecimal("0.02") : usdSafetyReserve;
        globalDailyMaxCalls = value(globalDailyMaxCalls, 2_000);
        globalDailyMaxInputTokens = value(globalDailyMaxInputTokens, 10_000_000);
        globalDailyMaxOutputTokens = value(globalDailyMaxOutputTokens, 2_000_000);
        globalDailyMaxConcurrency = value(globalDailyMaxConcurrency, 4);
        stageMaxCalls = copy(stageMaxCalls);
        stageMaxInputTokens = copy(stageMaxInputTokens);
        stageMaxOutputTokens = copy(stageMaxOutputTokens);
        stageMaxConcurrency = copy(stageMaxConcurrency);
        stageMaxOutputTokensPerCall =
                stageMaxOutputTokensPerCall == null ? Map.of() : Map.copyOf(stageMaxOutputTokensPerCall);
        frozenPrices = frozenPrices == null ? "" : frozenPrices.strip();
        reconciliationAbsoluteTolerance =
                reconciliationAbsoluteTolerance == null ? new BigDecimal("0.01") : reconciliationAbsoluteTolerance;
        reconciliationRelativeTolerance =
                reconciliationRelativeTolerance == null ? new BigDecimal("0.05") : reconciliationRelativeTolerance;
        ZoneId.of(zoneId);
    }

    public ZoneId periodZone() {
        return ZoneId.of(zoneId);
    }

    public BudgetManifest manifest() {
        var total = new BudgetManifest.Limits(
                maxCalls,
                maxInputTokens,
                maxOutputTokens,
                maxConcurrency,
                Math.toIntExact(Math.min(Integer.MAX_VALUE, maxOutputTokens)));
        var stages = new EnumMap<PaidCallStage, BudgetManifest.Limits>(PaidCallStage.class);
        for (var stage : PaidCallStage.values()) {
            var key = yaml(stage);
            stages.put(
                    stage,
                    new BudgetManifest.Limits(
                            stageMaxCalls.getOrDefault(key, maxCalls),
                            stageMaxInputTokens.getOrDefault(key, maxInputTokens),
                            stageMaxOutputTokens.getOrDefault(key, maxOutputTokens),
                            stageMaxConcurrency.getOrDefault(key, maxConcurrency),
                            stageMaxOutputTokensPerCall.getOrDefault(
                                    key,
                                    defaultOutputPerCall(
                                            stage, stageMaxOutputTokens.getOrDefault(key, maxOutputTokens)))));
        }
        var global = new BudgetManifest.Limits(
                globalDailyMaxCalls,
                globalDailyMaxInputTokens,
                globalDailyMaxOutputTokens,
                globalDailyMaxConcurrency,
                Math.toIntExact(Math.min(Integer.MAX_VALUE, globalDailyMaxOutputTokens)));
        return new BudgetManifest(
                maxArticles,
                total,
                stages,
                runDuration,
                maxUsd,
                usdSafetyReserve,
                allowUnverifiedCost,
                tokenReservationsEnabled,
                usdOnlyMode,
                globalDailyEnabled,
                global,
                prices(frozenPrices),
                reservationLease,
                reconciliationAbsoluteTolerance,
                reconciliationRelativeTolerance);
    }

    private static int defaultOutputPerCall(PaidCallStage stage, long stageMaximum) {
        var defaultMaximum = stage == PaidCallStage.EXTRACTION ? 16_384L : 4_096L;
        return Math.toIntExact(Math.min(defaultMaximum, stageMaximum));
    }

    static Map<BudgetManifest.PriceKey, BudgetManifest.Price> prices(String value) {
        if (value == null || value.isBlank()) return Map.of();
        var result = new LinkedHashMap<BudgetManifest.PriceKey, BudgetManifest.Price>();
        for (var entry : value.split(";")) {
            if (entry.isBlank()) continue;
            var fields = entry.split("\\|", -1);
            if (fields.length != 5) {
                throw new IllegalArgumentException("frozen price must be provider|model|input|output|cached");
            }
            var key = new BudgetManifest.PriceKey(fields[0], fields[1]);
            var price = new BudgetManifest.Price(decimal(fields[2]), decimal(fields[3]), decimal(fields[4]));
            if (result.putIfAbsent(key, price) != null) throw new IllegalArgumentException("duplicate frozen price");
        }
        return Map.copyOf(result);
    }

    private static BigDecimal decimal(String value) {
        try {
            return new BigDecimal(value.strip());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("invalid frozen price", failure);
        }
    }

    private static String yaml(PaidCallStage stage) {
        return stage.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static long value(Long value, long fallback) {
        return value == null ? fallback : value;
    }

    private static Map<String, Long> copy(Map<String, Long> value) {
        return value == null ? Map.of() : Map.copyOf(value);
    }
}
