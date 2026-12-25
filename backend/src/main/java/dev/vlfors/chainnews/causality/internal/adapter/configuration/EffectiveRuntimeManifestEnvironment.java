package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import dev.vlfors.chainnews.causality.internal.adapter.llm.CausalPromptResources;
import dev.vlfors.chainnews.causality.runtimemanifest.EffectiveRuntimeManifest;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Resolves only an explicit allow-list; credentials and arbitrary environment values can never enter the manifest. */
public final class EffectiveRuntimeManifestEnvironment {
    private EffectiveRuntimeManifestEnvironment() {}

    public static EffectiveRuntimeManifest capture(Environment environment, Map<String, ?> provenance) {
        var effective = new LinkedHashMap<String, Object>();
        effective.put("channels", channels(environment));
        effective.put("models", models(environment));
        effective.put("providers", providers(environment));
        effective.put("promptsAndPolicies", promptsAndPolicies(environment));
        effective.put("limits", limits(environment));
        effective.put("budgetsAndPrices", budgetsAndPrices(environment));
        effective.put("featureFlags", featureFlags(environment));

        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("application", environment.getProperty("spring.application.name", "chainnews"));
        metadata.put("buildVersion", environment.getProperty("chainnews.runtime.build-version", "UNKNOWN"));
        metadata.put("gitCommit", environment.getProperty("chainnews.runtime.git-commit", "UNKNOWN"));
        metadata.put(
                "activeProfiles",
                Arrays.stream(environment.getActiveProfiles()).sorted().toList());
        metadata.putAll(provenance);
        return new EffectiveRuntimeManifest(metadata, effective);
    }

    private static Map<String, Object> channels(Environment env) {
        return map(
                "eventExtraction", bool(env, "chainnews.events.extraction.enabled", false),
                "eventEmbedding", bool(env, "chainnews.events.embedding.enabled", false),
                "eventResolutionMessaging", bool(env, "chainnews.events.resolution.messaging.enabled", true),
                "eventIdentityReconciliation", bool(env, "chainnews.events.resolution.reconciliation-enabled", true),
                "candidateSearch", bool(env, "chainnews.candidates.enabled", true),
                "propositionExtractionV2", bool(env, "chainnews.events.extraction.propositions-v2-enabled", false),
                "propositionDiscoveryV2", bool(env, "chainnews.candidates.proposition-v2-enabled", false),
                "semanticOpenEndpoints", bool(env, "chainnews.candidates.semantic-open-endpoints-enabled", true),
                "impactExposure", bool(env, "chainnews.candidates.impact-exposure-enabled", false),
                "adjudication", bool(env, "chainnews.causality.adjudication-enabled", false),
                "mediatedPathOrchestration",
                        bool(env, "chainnews.causality.mediated-path-orchestration.enabled", false),
                "mediatedPathPersistence", bool(env, "chainnews.validation.mediated-paths-enabled", false),
                "validation", bool(env, "chainnews.validation.enabled", true),
                "graphProjection", bool(env, "chainnews.graph.enabled", true));
    }

    private static Map<String, Object> models(Environment env) {
        return map(
                "extraction", text(env, "chainnews.events.extraction.model", ""),
                "embedding", text(env, "chainnews.events.embedding.model", ""),
                "embeddingVersion", text(env, "chainnews.events.embedding.model-version", ""),
                "lunaRoleSelector", text(env, "chainnews.causality.standard-model-route", ""),
                "terraRoleSelector", text(env, "chainnews.causality.terra-model-route", ""),
                "solRoleSelector", text(env, "chainnews.causality.sol-model-route", ""));
    }

    private static Map<String, Object> providers(Environment env) {
        boolean terraRouting = bool(env, "chainnews.causality.terra-routing.enabled", false);
        var routes = new ArrayList<Map<String, Object>>();
        if (terraRouting && present(env, "chainnews.causality.terra-routing.groq-api-key")) {
            routes.add(route("groq", text(env, "chainnews.causality.terra-routing.groq-model", "")));
        }
        if (terraRouting
                && present(env, "chainnews.causality.terra-routing.cloudflare-account-id")
                && present(env, "chainnews.causality.terra-routing.cloudflare-api-token")) {
            routes.add(route("cloudflare", text(env, "chainnews.causality.terra-routing.cloudflare-model", "")));
        }
        if (terraRouting) {
            routes.add(route("openrouter", text(env, "chainnews.causality.terra-routing.openrouter-model", "")));
        }
        return map(
                "analysis", text(env, "chainnews.causality.provider", "configured-chat-model"),
                "embedding", text(env, "chainnews.events.embedding.provider", "none"),
                "terraFailoverEnabled", terraRouting,
                "terraRouteTimeout", duration(env, "chainnews.causality.terra-routing.timeout", "PT60S"),
                "terraRoutes", List.copyOf(routes));
    }

    private static Map<String, Object> promptsAndPolicies(Environment env) {
        return map(
                "extractionPrompt",
                "event-extraction-prompt-v13-episode-reference",
                "extractionSchema",
                "event-extraction-response-v8-open-mentions-v1",
                "propositionContract",
                "relation-proposition-v2",
                "causalPrompt",
                text(env, "chainnews.causality.prompt-version", CausalPromptResources.PROMPT_VERSION),
                "causalSchema",
                text(env, "chainnews.causality.schema-version", CausalPromptResources.SCHEMA_VERSION),
                "reviewPrompt",
                "causal-adjudication-prompt-v10-field-contract",
                "reviewSchema",
                "causal-adjudication-schema-v4",
                "analysis",
                text(env, "chainnews.causality.analysis-version", "causal-analysis-v2"),
                "temporal",
                text(env, "chainnews.causality.temporal-policy-version", "causal-temporal-v1"),
                "evidenceSelection",
                text(env, "chainnews.causality.evidence-selection-policy-version", "causal-evidence-selection-v1"),
                "qualityGate",
                text(env, "chainnews.causality.quality-gate-version", "causal-quality-gate-v1"),
                "routing",
                text(env, "chainnews.causality.routing-policy-version", "causal-routing-v1"),
                "candidateSearch",
                text(env, "chainnews.candidates.search-version", "candidate-search-v3-open-endpoints"),
                "candidateType",
                text(env, "chainnews.candidates.type-policy-version", "candidate-type-compatibility-v3"),
                "candidateEntity",
                text(env, "chainnews.candidates.entity-policy-version", "candidate-entity-policy-v6"),
                "verification",
                "causal-verification-v6-mechanism-discovery",
                "scoring",
                "causal-support-score-v1",
                "decision",
                "causal-decision-v4",
                "finalActivation",
                "final-verdict-activation-v4",
                "openPublication",
                "open-proposition-publication-v1");
    }

    private static Map<String, Object> limits(Environment env) {
        return map(
                "candidateConfigGeneration", number(env, "chainnews.candidates.config-generation", "12"),
                "candidateWindow", duration(env, "chainnews.candidates.window", "P30D"),
                "candidateTopK", number(env, "chainnews.candidates.top-k", "20"),
                "candidateAuditTopM", number(env, "chainnews.candidates.audit-top-m", "100"),
                "propositionSourceQuota", number(env, "chainnews.candidates.proposition-source-quota", "10"),
                "unknownTimeSourceQuota", number(env, "chainnews.candidates.unknown-time-source-quota", "0"),
                "impactExposureQuota", number(env, "chainnews.candidates.impact-exposure-quota", "0"),
                "semanticOpenEndpointsLimit", number(env, "chainnews.candidates.semantic-open-endpoints-limit", "4"),
                "maxPairsPerBatch", number(env, "chainnews.causality.max-pairs-per-batch", "6"),
                "maxMechanismSteps", number(env, "chainnews.causality.max-mechanism-steps", "6"),
                "reviewRecallAuditPercent", 0,
                "providerMaxAttempts", number(env, "chainnews.causality.provider-max-attempts", "3"),
                "groupQuietPeriod", duration(env, "chainnews.causality.group-quiet-period", "PT5M"),
                "groupMaxWait", duration(env, "chainnews.causality.group-max-wait", "PT30M"),
                "workLease", duration(env, "chainnews.causality.lease", "PT10M"),
                "mediatedPathLease", duration(env, "chainnews.causality.mediated-path-orchestration.lease", "PT10M"),
                "mediatedPathMaxAttempts",
                        number(env, "chainnews.causality.mediated-path-orchestration.max-attempts", "3"));
    }

    private static Map<String, Object> budgetsAndPrices(Environment env) {
        return map(
                "analysisDailyUsd", text(env, "chainnews.causality.analysis-daily-budget-usd", ""),
                "adjudicationDailyUsd", text(env, "chainnews.causality.adjudication-daily-budget-usd", ""),
                "impactExposureDailyUsd", text(env, "chainnews.candidates.impact-exposure-daily-budget-usd", "0"),
                "lunaInputPerMillionUsd", number(env, "chainnews.causality.luna-input-cost-per-million-usd", "0"),
                "lunaOutputPerMillionUsd", number(env, "chainnews.causality.luna-output-cost-per-million-usd", "0"),
                "terraInputPerMillionUsd", number(env, "chainnews.causality.terra-input-cost-per-million-usd", "0"),
                "terraOutputPerMillionUsd", number(env, "chainnews.causality.terra-output-cost-per-million-usd", "0"),
                "solInputPerMillionUsd", number(env, "chainnews.causality.sol-input-cost-per-million-usd", "0"),
                "solOutputPerMillionUsd", number(env, "chainnews.causality.sol-output-cost-per-million-usd", "0"));
    }

    private static Map<String, Object> featureFlags(Environment env) {
        return map(
                "shadowMode", bool(env, "chainnews.causality.adjudication-shadow-mode", true),
                "productionEdges", bool(env, "chainnews.causality.adjudication-production-edges-enabled", false),
                "publicationEnabled",
                        !bool(env, "chainnews.causality.adjudication-shadow-mode", true)
                                && bool(env, "chainnews.causality.adjudication-production-edges-enabled", false),
                "finalVerdictV2", bool(env, "chainnews.causality.final-verdict-v2-enabled", true),
                "pairAnalysisReuse", bool(env, "chainnews.causality.pair-analysis-reuse-enabled", false),
                "revisionV2", bool(env, "chainnews.validation.revision-v2-enabled", false),
                "mediatedPathManifest",
                        bool(env, "chainnews.causality.mediated-path-orchestration.manifest-enabled", true));
    }

    private static Map<String, Object> route(String provider, String model) {
        return map("provider", provider, "outboundModel", model);
    }

    private static boolean present(Environment env, String name) {
        var value = env.getProperty(name);
        return value != null && !value.isBlank();
    }

    private static boolean bool(Environment env, String name, boolean fallback) {
        return env.getProperty(name, Boolean.class, fallback);
    }

    private static String text(Environment env, String name, String fallback) {
        return env.getProperty(name, fallback).strip();
    }

    private static BigDecimal number(Environment env, String name, String fallback) {
        return new BigDecimal(env.getProperty(name, fallback)).stripTrailingZeros();
    }

    private static String duration(Environment env, String name, String fallback) {
        return DurationStyle.detectAndParse(env.getProperty(name, fallback)).toString();
    }

    private static Map<String, Object> map(Object... values) {
        var result = new LinkedHashMap<String, Object>();
        for (int index = 0; index < values.length; index += 2) {
            result.put((String) values[index], values[index + 1]);
        }
        return Map.copyOf(result);
    }
}
