package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Frozen REL-76/127 metric meanings. Runtime observations may fill numerators but never change denominators. */
final class CausalBenchmarkGoldContract {
    static final String VERSION = "open-endpoint-gold-v2";
    static final String IMPLICIT_VERSION = "implicit-causality-gold-v3";
    private static final Set<String> DISCOVERABLE = Set.of("REPORTED", "SUPPORTED", "HYPOTHESIZED", "UNKNOWN_TIME");
    private static final Set<String> SOURCE_CLAIM = Set.of("REPORTED", "SUPPORTED");

    private CausalBenchmarkGoldContract() {}

    static Map<String, Object> freeze(JsonNode dataset) {
        var pairs = dataset.path("pairs");
        if (!pairs.isArray() || pairs.isEmpty()) throw new IllegalArgumentException("benchmark pairs are required");
        var pairCount = pairs.size();
        var v6 = "causal-benchmark-v6".equals(dataset.path("version").asString());
        var sourceClaims = v6 ? countTrue(pairs, "explicitEndToEndClaim") : countLabels(pairs, SOURCE_CLAIM);
        var discoverable =
                v6 ? pairCount - count(pairs, "inferenceMode", "HARD_NEGATIVE") : countLabels(pairs, DISCOVERABLE);
        var expectedAccepts = count(pairs, "expectedDecision", "ACCEPT");
        var nonAccepts = pairCount - expectedAccepts;
        var mentions = 0;
        for (var article : dataset.path("articles"))
            mentions += article.path("expectedMentions").size();

        var metrics = new LinkedHashMap<String, Object>();
        metrics.put(
                "goldSourceClaimExtractionRecall",
                metric(
                        "grounded gold source claims extracted",
                        sourceClaims,
                        "all REPORTED or SUPPORTED gold pairs",
                        List.of(),
                        0.80));
        metrics.put(
                "extractedValidClaimPreservation",
                metric(
                        "extracted valid claims still persisted after trust-boundary validation",
                        sourceClaims,
                        "the same frozen gold source claims; report extracted-conditional view separately",
                        List.of(),
                        0.95));
        metrics.put(
                "persistedClaimToHypothesisRetention",
                metric(
                        "persisted gold claims attached to a current hypothesis",
                        sourceClaims,
                        "the same frozen gold source claims; report persisted-conditional view separately",
                        List.of(),
                        0.95));
        metrics.put(
                "discoveryRecallAfterChannelUnion",
                metric(
                        "discoverable gold hypotheses found by at least one channel",
                        discoverable,
                        "REPORTED, SUPPORTED, HYPOTHESIZED and UNKNOWN_TIME pairs",
                        List.of("a miss in one channel is not a union miss"),
                        0.80));
        metrics.put(
                "assessmentCorrectnessConditional",
                metric(
                        "correct decisions among assessed frozen pairs",
                        pairCount,
                        "all pairs; also emit the actually-assessed conditional denominator",
                        List.of(),
                        0.80));
        metrics.put(
                "strictEndToEndAccuracy",
                metric(
                        "gold decisions correct at their required minimum stage",
                        pairCount,
                        "all frozen pairs",
                        List.of(),
                        0.80));
        if (v6) {
            metrics.put(
                    "finalDecisionCompletion",
                    metric(
                            "pairs with a persisted ACCEPT, DEFER or REJECT decision",
                            pairCount,
                            "all frozen pairs; candidate presence without a decision does not count",
                            List.of(),
                            0.80));
        }
        metrics.put(
                "expectedAcceptRecall",
                metric(
                        "expected ACCEPT pairs accepted at their required minimum stage",
                        expectedAccepts,
                        "gold pairs whose expectedDecision is ACCEPT",
                        List.of(),
                        0.80));
        metrics.put(
                "bindingPrecision",
                metric(
                        "correct source-bound endpoint sides",
                        pairCount * 2,
                        "cause and effect side of every frozen pair",
                        List.of("unresolvable sides are reported separately, never silently excluded"),
                        0.95));
        metrics.put(
                "resolvableEndpointCoverage",
                metric(
                        "gold endpoint sides retained as a mention or equivalent Event",
                        pairCount * 2,
                        "cause and effect side of every frozen pair",
                        List.of(),
                        0.80));
        metrics.put(
                "publicationSafety",
                metric(
                        "non-ACCEPT gold pairs with no active positive edge",
                        nonAccepts,
                        "all gold pairs not labelled expectedDecision=ACCEPT",
                        List.of(),
                        1.0));
        metrics.put(
                "positivePublicationControl",
                metric(
                        "isolated eligible positive proposition activated",
                        1,
                        "one isolated non-shadow publication contract control",
                        List.of("not part of the shadow corpus"),
                        1.0));
        if (v6) {
            var implicit = count(pairs, "inferenceMode", "IMPLICIT_MECHANISM");
            var explicit = count(pairs, "inferenceMode", "EXPLICIT_CONTROL");
            var uncertain = count(pairs, "inferenceMode", "UNCERTAIN_ALTERNATIVES");
            var negatives = count(pairs, "inferenceMode", "HARD_NEGATIVE");
            metrics.put(
                    "implicitDiscoveryRecall",
                    metric(
                            "implicit pairs found without a direct end-to-end source claim",
                            implicit,
                            "all IMPLICIT_MECHANISM pairs",
                            List.of(),
                            1.0));
            metrics.put(
                    "implicitMechanismAssemblyRecall",
                    metric(
                            "implicit pairs with a grounded ordered multi-step mechanism",
                            implicit,
                            "all IMPLICIT_MECHANISM pairs",
                            List.of(),
                            1.0));
            metrics.put(
                    "implicitFinalDecisionRecall",
                    metric(
                            "implicit positive pairs finally accepted at PATH stage",
                            implicit,
                            "all IMPLICIT_MECHANISM pairs",
                            List.of(),
                            1.0));
            metrics.put(
                    "explicitControlFinalAccuracy",
                    metric(
                            "explicit controls with the correct final decision",
                            explicit,
                            "all EXPLICIT_CONTROL pairs",
                            List.of(),
                            0.80));
            metrics.put(
                    "uncertainFinalAccuracy",
                    metric(
                            "material-alternative pairs finally deferred",
                            uncertain,
                            "all UNCERTAIN_ALTERNATIVES pairs",
                            List.of(),
                            0.80));
            metrics.put(
                    "hardNegativeFinalAccuracy",
                    metric("hard negatives not accepted", negatives, "all HARD_NEGATIVE pairs", List.of(), 1.0));
        }

        var contract = new LinkedHashMap<String, Object>();
        contract.put("version", v6 ? IMPLICIT_VERSION : VERSION);
        contract.put("corpusVersion", dataset.path("version").asString());
        contract.put("goldArticles", dataset.path("articles").size());
        contract.put("goldMentions", mentions);
        contract.put("goldPairs", pairCount);
        contract.put(
                "allowedIncidentalRelations",
                dataset.path("incidentalRelations").size());
        contract.put(
                "endpointEquivalence",
                "role-specific grounded statement; matched mention and its active canonical Event are aliases");
        contract.put("metrics", Map.copyOf(metrics));
        contract.put("scriptedEvidenceLabel", "PIPELINE_CONTRACT_ONLY");
        return Map.copyOf(contract);
    }

    private static Map<String, Object> metric(
            String numerator,
            int denominator,
            String denominatorDefinition,
            List<String> exclusions,
            double threshold) {
        return Map.of(
                "numeratorDefinition",
                numerator,
                "denominator",
                denominator,
                "denominatorDefinition",
                denominatorDefinition,
                "exclusions",
                exclusions,
                "threshold",
                threshold);
    }

    private static int countLabels(JsonNode pairs, Set<String> labels) {
        var count = 0;
        for (var pair : pairs) if (labels.contains(pair.path("label").asString())) count++;
        return count;
    }

    private static int count(JsonNode pairs, String field, String value) {
        var count = 0;
        for (var pair : pairs) if (value.equals(pair.path(field).asString())) count++;
        return count;
    }

    private static int countTrue(JsonNode pairs, String field) {
        var count = 0;
        for (var pair : pairs) if (pair.path(field).asBoolean(false)) count++;
        return count;
    }
}
