package dev.vlfors.chainnews;

import dev.vlfors.chainnews.events.internal.adapter.llm.EventExtractionPromptFactory;
import dev.vlfors.chainnews.events.internal.adapter.llm.SpringAiEventExtractor;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalBenchmarkRunManifestTest {

    @Test
    void theSameEffectiveInputsProduceTheSameManifestFingerprint() {
        var dataset = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        var first = new MockEnvironment()
                .withProperty("chainnews.causality.group-quiet-period", "PT5M")
                .withProperty("chainnews.causality.group-max-wait", "PT30M")
                .withProperty("chainnews.candidates.unknown-time-source-quota", "10")
                .withProperty("chainnews.causality.review-recall-audit-percent", "100");
        var second = new MockEnvironment()
                .withProperty("chainnews.causality.group-max-wait", "PT30M")
                .withProperty("chainnews.causality.group-quiet-period", "PT5M")
                .withProperty("chainnews.causality.review-recall-audit-percent", "100")
                .withProperty("chainnews.candidates.unknown-time-source-quota", "10");

        var a = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, first, false, "FIXED:2026-11-14T00:00:00Z", "script-v1");
        var b = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, second, false, "FIXED:2026-11-14T00:00:00Z", "script-v1");

        assertThat(a.get("fingerprint")).isEqualTo(b.get("fingerprint"));
        assertThat(a)
                .containsEntry("datasetSha256", b.get("datasetSha256"))
                .containsEntry("groupQuietPeriod", "PT5M")
                .containsEntry("diagnosticZeroQuiet", false)
                .containsEntry("gitTreeState", "UNVERIFIED")
                .containsEntry("extractionPromptVersion", EventExtractionPromptFactory.PROMPT_VERSION)
                .containsEntry("extractionSchemaVersion", SpringAiEventExtractor.SCHEMA_VERSION)
                .containsEntry("reviewPromptVersion", "causal-adjudication-prompt-v10-field-contract")
                .containsEntry("unknownTimeSourceQuota", 10)
                .containsEntry("reviewRecallAuditPercent", 0)
                .containsEntry("maxUsd", new BigDecimal("3.00"))
                .containsEntry("usdSafetyReserve", new BigDecimal("0.02"))
                .containsEntry("dispatchStopUsd", new BigDecimal("2.98"))
                .containsEntry("maxCalls", 2_000L)
                .containsEntry("reviewCallsPerPair", 0L)
                .containsEntry("paidLimitContract", "CALLS_AND_USD_ONLY")
                .containsEntry("localLimitPolicy", "RECORD_LOCALLY_CONTINUE_GLOBAL_FLOW")
                .containsEntry("runDecisionOwner", "CAUSAL_BENCHMARK_RUN_GOVERNOR")
                .containsEntry("finalPathReservationMode", "ALL_REMAINING_CALL_CAPACITY_PRIORITY_ONLY")
                .containsEntry("finalPathRoundTermination", "NO_REQUIRED_BATCH_OR_REPEATED_FINGERPRINT")
                .containsEntry("analysisCallTimeout", "PT90S")
                .containsEntry("reviewCallTimeout", "PT4M")
                .containsEntry("retryBaseDelay", "PT10S")
                .containsEntry("selectedPairPreflightPercent", 75)
                .containsEntry("finalPathCallTimeout", "PT4M")
                .containsEntry("finalPathPaceBase", "PT1S")
                .containsEntry("finalPathPaceMax", "PT8S")
                .containsEntry("usageRetryAttempts", 5)
                .containsEntry("usageRetryBase", "PT1S")
                .containsEntry("usageRetryMax", "PT8S")
                .containsEntry("usageRequestTimeout", "PT5S")
                .containsEntry("usageRecheckInterval", "PT1M")
                .containsEntry("productionEdgesEnabled", false);
        assertThat(a.get("runtimeFingerprint")).isEqualTo(b.get("runtimeFingerprint"));
        assertThat(a.get("effectiveRuntimeManifest"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("fingerprint", a.get("runtimeFingerprint"))
                .containsKeys("provenance", "effective");
        @SuppressWarnings("unchecked")
        var runtime = (Map<String, Object>) a.get("effectiveRuntimeManifest");
        @SuppressWarnings("unchecked")
        var effective = (Map<String, Object>) runtime.get("effective");
        @SuppressWarnings("unchecked")
        var contracts = (Map<String, Object>) effective.get("promptsAndPolicies");
        assertThat(contracts)
                .containsEntry("extractionPrompt", EventExtractionPromptFactory.PROMPT_VERSION)
                .containsEntry("extractionSchema", SpringAiEventExtractor.SCHEMA_VERSION);
        assertThat(a)
                .doesNotContainKeys(
                        "maxUniquePairs",
                        "maxPairAttempts",
                        "maxSearchUniquePairs",
                        "reservedPropositionUniquePairs",
                        "reservedOpenEndpointUniquePairs",
                        "maxInputTokens",
                        "maxOutputTokens",
                        "benchmarkTimeout",
                        "finalPathMaxOutputTokens",
                        "finalPathMaxRounds");
        assertThat(a.get("gitCommit")).asString().matches("UNKNOWN|[0-9a-f]{40,64}");
    }

    @Test
    void paidManifestRejectsMissingOrNonPositiveTechnicalCeilings() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var invalid = new MockEnvironment().withProperty("CHAINNEWS_BENCHMARK_MAX_CALLS", "0");
        var manifest = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.LIVE_OPENROUTER, invalid, false, "FIXED", "none");

        assertThatThrownBy(() -> CausalBenchmarkRunManifest.validatePaid(manifest))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ceilings");
    }

    @Test
    void paidManifestRejectsAReserveThatConsumesTheWholeUsdBudget() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var invalid = new MockEnvironment()
                .withProperty("CHAINNEWS_BENCHMARK_MAX_USD", "2.00")
                .withProperty("CHAINNEWS_BENCHMARK_USD_SAFETY_RESERVE", "2.00");
        var manifest = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.LIVE_OPENROUTER, invalid, false, "FIXED", "none");

        assertThatThrownBy(() -> CausalBenchmarkRunManifest.validatePaid(manifest))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ceilings");
    }

    @Test
    void businessValidationEnvelopeLeavesRoomAfterTheObservedInterruptedRun() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var manifest = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.LIVE_OPENROUTER, new MockEnvironment(), false, "FIXED", "none");
        var callsUsedByInterruptedRun = 396L;
        var remainingBusinessValidationCalls = 1_604L;

        assertThat(((Number) manifest.get("maxCalls")).longValue())
                .isEqualTo(callsUsedByInterruptedRun + remainingBusinessValidationCalls);
        assertThat(manifest)
                .containsEntry("maxUsd", new BigDecimal("3.00"))
                .containsEntry("localLimitPolicy", "RECORD_LOCALLY_CONTINUE_GLOBAL_FLOW");
    }

    @Test
    void legacyLocalCeilingVariablesCannotChangeTheBusinessValidationContract() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var legacy = new MockEnvironment()
                .withProperty("CHAINNEWS_BENCHMARK_MAX_PAIR_ATTEMPTS", "0")
                .withProperty("CHAINNEWS_BENCHMARK_MAX_INPUT_TOKENS", "1")
                .withProperty("CHAINNEWS_BENCHMARK_TIMEOUT", "PT1S")
                .withProperty("CHAINNEWS_BENCHMARK_FINAL_PATH_MAX_OUTPUT_TOKENS", "1");
        var manifest = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.LIVE_OPENROUTER, legacy, false, "FIXED", "none");

        CausalBenchmarkRunManifest.validatePaid(manifest);
        assertThat(manifest)
                .doesNotContainKeys(
                        "maxPairAttempts", "maxInputTokens", "benchmarkTimeout", "finalPathMaxOutputTokens");
    }

    @Test
    void paidManifestRejectsTheTestProfilesZeroQuietUnlessExplicitlyDiagnostic() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var zero = new MockEnvironment()
                .withProperty("chainnews.causality.group-quiet-period", "PT0S")
                .withProperty("chainnews.causality.group-max-wait", "PT30M");

        var paid = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.LIVE_OPENROUTER, zero, false, "FIXED", "none");
        assertThatThrownBy(() -> CausalBenchmarkRunManifest.validatePaid(paid))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("zero quiet period");

        var diagnostic = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.LIVE_OPENROUTER, zero, true, "FIXED", "none");
        CausalBenchmarkRunManifest.validatePaid(diagnostic);
    }

    @Test
    void commitModelsPoliciesAndSeedChangeTheFingerprint() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var first = new MockEnvironment()
                .withProperty("chainnews.benchmark.git-commit", "0123456789012345678901234567890123456789")
                .withProperty("chainnews.benchmark.random-seed", "73")
                .withProperty("chainnews.causality.terra-model-route", "terra-a");
        var second = new MockEnvironment()
                .withProperty("chainnews.benchmark.git-commit", "0123456789012345678901234567890123456789")
                .withProperty("chainnews.benchmark.random-seed", "74")
                .withProperty("chainnews.causality.terra-model-route", "terra-a");

        var a = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, first, false, "FIXED", "script-v1");
        var b = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, second, false, "FIXED", "script-v1");

        assertThat(a)
                .containsEntry("gitCommit", "0123456789012345678901234567890123456789")
                .containsEntry("randomSeed", 73)
                .containsEntry("terraModel", "terra-a");
        assertThat(a.get("fingerprint")).isNotEqualTo(b.get("fingerprint"));
    }

    @Test
    void providerModelPricesAreFrozenIntoTheManifestFingerprint() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var first =
                new MockEnvironment().withProperty("CHAINNEWS_BENCHMARK_FROZEN_PRICES", "groq|qwen/model-a|1|2|0.5");
        var second =
                new MockEnvironment().withProperty("CHAINNEWS_BENCHMARK_FROZEN_PRICES", "groq|qwen/model-a|1.1|2|0.5");

        var a = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, first, false, "FIXED", "script-v1");
        var b = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, second, false, "FIXED", "script-v1");

        assertThat(a.get("pricing")).asInstanceOf(InstanceOfAssertFactories.MAP).containsKey("groq/qwen/model-a");
        assertThat(a.get("fingerprint")).isNotEqualTo(b.get("fingerprint"));
    }

    @Test
    void credentialsNeverEnterTheBenchmarkRuntimeManifest() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var secret = "sk-benchmark-secret";
        var environment = new MockEnvironment()
                .withProperty("chainnews.causality.terra-routing.enabled", "true")
                .withProperty("chainnews.causality.terra-routing.groq-api-key", secret)
                .withProperty("chainnews.openrouter.api-key", "another-secret");

        var manifest = CausalBenchmarkRunManifest.create(
                dataset, BenchmarkProviderMode.SCRIPTED, environment, false, "FIXED", "script-v1");

        assertThat(manifest.get("effectiveRuntimeManifest").toString())
                .doesNotContain(secret, "another-secret", "api-key", "token");
    }
}
