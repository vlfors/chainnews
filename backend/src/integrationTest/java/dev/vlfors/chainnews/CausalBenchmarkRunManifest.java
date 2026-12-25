package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.adapter.llm.CausalPromptResources;
import dev.vlfors.chainnews.causality.internal.application.analysis.BenchmarkCost;
import dev.vlfors.chainnews.causality.internal.application.analysis.PaidBenchmarkQuietPeriod;
import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionPromptFactory;
import dev.vlfors.chainnews.events.internal.adapter.llm.SpringAiEventExtractor;
import dev.vlfors.chainnews.causality.internal.adapter.configuration.EffectiveRuntimeManifestEnvironment;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifest;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Reproducible, secret-free effective inputs of one causal benchmark execution. */
final class CausalBenchmarkRunManifest {
    static final String VERSION = "causal-run-manifest-v13-usd-reserve";

    private CausalBenchmarkRunManifest() {}

    static Map<String, Object> create(
            JsonNode dataset,
            BenchmarkProviderMode providerMode,
            Environment environment,
            boolean diagnosticZeroQuiet,
            String clockMode,
            String scriptVersion) {
        var runtime =
                EffectiveRuntimeManifestEnvironment.capture(environment, Map.of("flywaySchemaVersion", "UNKNOWN"));
        return create(dataset, providerMode, environment, diagnosticZeroQuiet, clockMode, scriptVersion, runtime);
    }

    static Map<String, Object> create(
            JsonNode dataset,
            BenchmarkProviderMode providerMode,
            Environment environment,
            boolean diagnosticZeroQuiet,
            String clockMode,
            String scriptVersion,
            EffectiveRuntimeManifest runtimeManifest) {
        var effective = new TreeMap<String, Object>();
        effective.put("datasetVersion", dataset.path("version").asText("unknown"));
        effective.put("datasetId", dataset.path("datasetId").asText("unknown"));
        effective.put(
                "rel143ContractVersion",
                dataset.path("rel143Contract").path("version").asText("none"));
        effective.put("datasetSha256", sha256(dataset.toString()));
        effective.put("providerMode", providerMode.name());
        effective.put("clockMode", clockMode);
        effective.put("scriptVersion", scriptVersion == null ? "none" : scriptVersion);
        effective.put("gitCommit", property(environment, "chainnews.benchmark.git-commit", gitHead()));
        effective.put("gitTreeState", property(environment, "chainnews.benchmark.git-tree-state", "UNVERIFIED"));
        effective.put("randomSeed", integer(environment, "chainnews.benchmark.random-seed", 0));
        effective.put(
                "pricingVersion", property(environment, "chainnews.benchmark.pricing-version", "benchmark-prices-v1"));
        effective.put(
                "pricing",
                BenchmarkCost.printablePrices(BenchmarkCost.parseFrozenPrices(
                        property(environment, "CHAINNEWS_BENCHMARK_FROZEN_PRICES", ""))));
        effective.put("extractionModel", property(environment, "chainnews.events.extraction.model", ""));
        effective.put("embeddingModel", property(environment, "chainnews.events.embedding.model", ""));
        effective.put("embeddingModelVersion", property(environment, "chainnews.events.embedding.model-version", ""));
        var lunaModel = property(environment, "chainnews.causality.standard-model-route", "");
        var terraModel = property(environment, "chainnews.causality.terra-model-route", "");
        var solModel = property(environment, "chainnews.causality.sol-model-route", "");
        effective.put("lunaModel", lunaModel);
        effective.put("terraModel", terraModel);
        effective.put("solModel", solModel);
        effective.put(
                "roleCollapse", !lunaModel.isBlank() && lunaModel.equals(terraModel) && lunaModel.equals(solModel));
        effective.put("terraRoutingEnabled", bool(environment, "chainnews.causality.terra-routing.enabled", false));
        effective.put("extractionPromptVersion", EventExtractionPromptFactory.PROMPT_VERSION);
        effective.put("extractionSchemaVersion", SpringAiEventExtractor.SCHEMA_VERSION);
        effective.put("lunaPromptVersion", CausalPromptResources.PROMPT_VERSION);
        effective.put("lunaSchemaVersion", "causal-schema-v2");
        effective.put("reviewPromptVersion", "causal-adjudication-prompt-v10-field-contract");
        effective.put("reviewSchemaVersion", "causal-adjudication-schema-v4");
        effective.put("candidateConfigGeneration", integer(environment, "chainnews.candidates.config-generation", 12));
        effective.put(
                "candidateSearchVersion",
                property(environment, "chainnews.candidates.search-version", "candidate-search-v3-open-endpoints"));
        effective.put(
                "candidateTypePolicyVersion",
                property(environment, "chainnews.candidates.type-policy-version", "candidate-type-compatibility-v3"));
        effective.put(
                "candidateEntityPolicyVersion",
                property(environment, "chainnews.candidates.entity-policy-version", "candidate-entity-policy-v6"));
        effective.put(
                "propositionSourceQuota", integer(environment, "chainnews.candidates.proposition-source-quota", 10));
        effective.put(
                "unknownTimeSourceQuota", integer(environment, "chainnews.candidates.unknown-time-source-quota", 0));
        effective.put("impactExposureQuota", integer(environment, "chainnews.candidates.impact-exposure-quota", 0));
        effective.put("impactExposureTopN", integer(environment, "chainnews.candidates.impact-exposure-top-n", 50));
        effective.put("reviewRecallAuditPercent", 0);
        effective.put("shadowMode", bool(environment, "chainnews.causality.adjudication-shadow-mode", true));
        effective.put(
                "productionEdgesEnabled",
                bool(environment, "chainnews.causality.adjudication-production-edges-enabled", false));
        effective.put("groupQuietPeriod", property(environment, "chainnews.causality.group-quiet-period", "PT5M"));
        effective.put("groupMaxWait", property(environment, "chainnews.causality.group-max-wait", "PT30M"));
        effective.put("workerDelay", property(environment, "chainnews.causality.worker-delay", "PT1S"));
        effective.put("lease", property(environment, "chainnews.causality.lease", "PT10M"));
        effective.put(
                "analysisCallTimeout", property(environment, "chainnews.causality.analysis-call-timeout", "PT90S"));
        effective.put("reviewCallTimeout", property(environment, "chainnews.causality.review-call-timeout", "PT4M"));
        effective.put("retryBaseDelay", property(environment, "chainnews.causality.retry-base-delay", "PT10S"));
        effective.put(
                "reviewRetryBaseDelay", property(environment, "chainnews.causality.review-retry-base-delay", "PT1M"));
        effective.put(
                "reviewRetryMaxDelay", property(environment, "chainnews.causality.review-retry-max-delay", "PT1H"));
        effective.put("providerMaxAttempts", integer(environment, "chainnews.causality.provider-max-attempts", 3));
        effective.put("repairAttempts", integer(environment, "chainnews.causality.repair-attempts", 1));
        effective.put("pairRedriveAttempts", integer(environment, "chainnews.causality.pair-redrive-attempts", 2));
        effective.put("diagnosticZeroQuiet", diagnosticZeroQuiet);
        effective.put(
                "selectedPairPreflightPercent",
                dataset.path("diagnosticProfile")
                        .path("minimumSelectedPairPreflightPercent")
                        .asInt(CausalBenchmarkSelectedPairPreflight.DEFAULT_SUCCESS_PERCENT));
        var maxUsd = decimal(environment, "CHAINNEWS_BENCHMARK_MAX_USD", "3.00");
        var usdSafetyReserve = decimal(environment, "CHAINNEWS_BENCHMARK_USD_SAFETY_RESERVE", "0.02");
        effective.put("maxUsd", maxUsd);
        effective.put("usdSafetyReserve", usdSafetyReserve);
        effective.put("dispatchStopUsd", maxUsd.subtract(usdSafetyReserve));
        effective.put("maxCalls", longValue(environment, "CHAINNEWS_BENCHMARK_MAX_CALLS", 2_000));
        effective.put("reviewCallsPerPair", 0L);
        effective.put("paidLimitContract", "CALLS_AND_USD_ONLY");
        effective.put("localLimitPolicy", "RECORD_LOCALLY_CONTINUE_GLOBAL_FLOW");
        effective.put("runDecisionOwner", "CAUSAL_BENCHMARK_RUN_GOVERNOR");
        effective.put("finalPathReservationMode", "ALL_REMAINING_CALL_CAPACITY_PRIORITY_ONLY");
        effective.put("finalPathRoundTermination", "NO_REQUIRED_BATCH_OR_REPEATED_FINGERPRINT");
        effective.put(
                "finalPathCallTimeout", property(environment, "CHAINNEWS_BENCHMARK_FINAL_PATH_CALL_TIMEOUT", "PT4M"));
        effective.put("finalPathPaceBase", property(environment, "CHAINNEWS_BENCHMARK_FINAL_PATH_PACE_BASE", "PT1S"));
        effective.put("finalPathPaceMax", property(environment, "CHAINNEWS_BENCHMARK_FINAL_PATH_PACE_MAX", "PT8S"));
        effective.put("usageRetryAttempts", integer(environment, "CHAINNEWS_BENCHMARK_USAGE_RETRY_ATTEMPTS", 5));
        effective.put("usageRetryBase", property(environment, "CHAINNEWS_BENCHMARK_USAGE_RETRY_BASE", "PT1S"));
        effective.put("usageRetryMax", property(environment, "CHAINNEWS_BENCHMARK_USAGE_RETRY_MAX", "PT8S"));
        effective.put(
                "usageRequestTimeout", property(environment, "CHAINNEWS_BENCHMARK_USAGE_REQUEST_TIMEOUT", "PT5S"));
        effective.put(
                "usageRecheckInterval", property(environment, "CHAINNEWS_BENCHMARK_USAGE_RECHECK_INTERVAL", "PT1M"));

        var runtime = runtimeManifest.withProvenance(Map.of(
                "runScope", dataset.path("version").asText("unknown"),
                "datasetSha256", effective.get("datasetSha256"),
                "providerMode", providerMode.name()));

        var result = new LinkedHashMap<String, Object>();
        result.put("version", VERSION);
        result.putAll(effective);
        result.put("effectiveRuntimeManifest", runtime.document());
        result.put("runtimeFingerprint", runtime.fingerprint());
        result.put(
                "fingerprint",
                sha256(effective.entrySet().stream()
                                .map(entry -> entry.getKey() + "=" + entry.getValue())
                                .reduce((left, right) -> left + "\n" + right)
                                .orElse("")
                        + "\nruntimeFingerprint=" + runtime.fingerprint()));
        return Map.copyOf(result);
    }

    static void validatePaid(Map<String, Object> manifest) {
        PaidManifestValues values = PaidManifestValues.from(manifest);
        PaidBenchmarkQuietPeriod.require(values.quietPeriod(), values.maxWait(), values.diagnosticZeroQuiet());
        if (values.maxUsd().signum() <= 0
                || values.usdSafetyReserve().signum() < 0
                || values.usdSafetyReserve().compareTo(values.maxUsd()) >= 0
                || values.dispatchStopUsd().compareTo(values.maxUsd().subtract(values.usdSafetyReserve())) != 0
                || values.dispatchStopUsd().signum() <= 0
                || values.maxCalls() <= 0
                || values.analysisCallTimeout().isNegative()
                || values.analysisCallTimeout().isZero()
                || values.reviewCallTimeout().isNegative()
                || values.reviewCallTimeout().isZero()
                || values.finalPathCallTimeout().isNegative()
                || values.finalPathCallTimeout().isZero()
                || values.finalPathPaceBase().isNegative()
                || values.finalPathPaceMax().isNegative()
                || values.finalPathPaceMax().compareTo(values.finalPathPaceBase()) < 0
                || values.usageRetryAttempts() <= 0
                || values.usageRetryBase().isNegative()
                || values.usageRetryMax().isNegative()
                || values.usageRetryMax().compareTo(values.usageRetryBase()) < 0
                || values.usageRequestTimeout().isNegative()
                || values.usageRequestTimeout().isZero()
                || values.usageRecheckInterval().isNegative()
                || values.usageRecheckInterval().isZero()
                || values.analysisCallTimeout().compareTo(values.lease()) >= 0
                || values.reviewCallTimeout().compareTo(values.lease()) >= 0
                || values.selectedPairPreflightPercent() <= 0
                || values.selectedPairPreflightPercent() > 100) {
            throw new IllegalStateException("paid benchmark ceilings must be positive");
        }
    }

    private static String property(Environment environment, String name, String fallback) {
        return environment.getProperty(name, fallback);
    }

    private static int integer(Environment environment, String name, int fallback) {
        return environment.getProperty(name, Integer.class, fallback);
    }

    private static boolean bool(Environment environment, String name, boolean fallback) {
        return environment.getProperty(name, Boolean.class, fallback);
    }

    private static long longValue(Environment environment, String name, long fallback) {
        return environment.getProperty(name, Long.class, fallback);
    }

    private static BigDecimal decimal(Environment environment, String name, String fallback) {
        return new BigDecimal(environment.getProperty(name, fallback));
    }

    /** Resolves loose and packed refs without invoking git; UNKNOWN is explicit and never presented as clean. */
    private static String gitHead() {
        var directory = Path.of("").toAbsolutePath().normalize();
        while (directory != null) {
            var git = directory.resolve(".git");
            if (Files.isDirectory(git)) return readGitHead(git);
            directory = directory.getParent();
        }
        return "UNKNOWN";
    }

    private static String readGitHead(Path git) {
        try {
            var head = Files.readString(git.resolve("HEAD")).trim();
            if (!head.startsWith("ref: ")) return commitOrUnknown(head);
            var ref = head.substring("ref: ".length());
            var loose = git.resolve(ref);
            if (Files.isRegularFile(loose))
                return commitOrUnknown(Files.readString(loose).trim());
            var packed = git.resolve("packed-refs");
            if (Files.isRegularFile(packed)) {
                for (var line : Files.readAllLines(packed)) {
                    if (!line.startsWith("#") && !line.startsWith("^") && line.endsWith(" " + ref)) {
                        return commitOrUnknown(line.substring(0, line.indexOf(' ')));
                    }
                }
            }
        } catch (IOException ignored) {
            // The manifest remains truthful through the explicit UNKNOWN value.
        }
        return "UNKNOWN";
    }

    private static String commitOrUnknown(String value) {
        return value.matches("[0-9a-fA-F]{40,64}") ? value.toLowerCase(Locale.ROOT) : "UNKNOWN";
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record PaidManifestValues(
            Duration quietPeriod,
            Duration maxWait,
            boolean diagnosticZeroQuiet,
            BigDecimal maxUsd,
            BigDecimal usdSafetyReserve,
            BigDecimal dispatchStopUsd,
            long maxCalls,
            Duration lease,
            Duration analysisCallTimeout,
            Duration reviewCallTimeout,
            Duration finalPathCallTimeout,
            Duration finalPathPaceBase,
            Duration finalPathPaceMax,
            int usageRetryAttempts,
            Duration usageRetryBase,
            Duration usageRetryMax,
            Duration usageRequestTimeout,
            Duration usageRecheckInterval,
            int selectedPairPreflightPercent) {
        static PaidManifestValues from(Map<String, Object> manifest) {
            return new PaidManifestValues(
                    Duration.parse(String.valueOf(manifest.get("groupQuietPeriod"))),
                    Duration.parse(String.valueOf(manifest.get("groupMaxWait"))),
                    Boolean.parseBoolean(String.valueOf(manifest.get("diagnosticZeroQuiet"))),
                    new BigDecimal(String.valueOf(manifest.get("maxUsd"))),
                    new BigDecimal(String.valueOf(manifest.get("usdSafetyReserve"))),
                    new BigDecimal(String.valueOf(manifest.get("dispatchStopUsd"))),
                    Long.parseLong(String.valueOf(manifest.get("maxCalls"))),
                    Duration.parse(String.valueOf(manifest.get("lease"))),
                    Duration.parse(String.valueOf(manifest.get("analysisCallTimeout"))),
                    Duration.parse(String.valueOf(manifest.get("reviewCallTimeout"))),
                    Duration.parse(String.valueOf(manifest.get("finalPathCallTimeout"))),
                    Duration.parse(String.valueOf(manifest.get("finalPathPaceBase"))),
                    Duration.parse(String.valueOf(manifest.get("finalPathPaceMax"))),
                    Integer.parseInt(String.valueOf(manifest.get("usageRetryAttempts"))),
                    Duration.parse(String.valueOf(manifest.get("usageRetryBase"))),
                    Duration.parse(String.valueOf(manifest.get("usageRetryMax"))),
                    Duration.parse(String.valueOf(manifest.get("usageRequestTimeout"))),
                    Duration.parse(String.valueOf(manifest.get("usageRecheckInterval"))),
                    Integer.parseInt(String.valueOf(manifest.get("selectedPairPreflightPercent"))));
        }
    }
}
