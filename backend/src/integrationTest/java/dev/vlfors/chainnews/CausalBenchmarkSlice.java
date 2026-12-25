package dev.vlfors.chainnews;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class CausalBenchmarkSlice {
    static final String IMPLICIT_DIAGNOSTIC_VARIANT = "implicit-causality-v1";

    private CausalBenchmarkSlice() {}

    /** V6 is already a bounded ten-pair canary; keep every class so the implicit gate cannot be diluted. */
    static ObjectNode implicitDiagnostic(JsonNode dataset) {
        if (!CausalBenchmarkFixtures.VERSION.equals(dataset.path("version").asString())) {
            throw new IllegalArgumentException("implicit diagnostic requires causal-benchmark-v6");
        }
        var slice = (ObjectNode) dataset.deepCopy();
        var profile = slice.putObject("diagnosticProfile");
        profile.put("version", IMPLICIT_DIAGNOSTIC_VARIANT);
        profile.put("articles", dataset.path("articles").size());
        profile.put("pairs", dataset.path("pairs").size());
        profile.put("maximumSelectedPairsPerTarget", 100);
        profile.put("requiredImplicitPositivePairs", 4);
        profile.put("requiredHardNegativePairs", 2);
        profile.put("minimumSelectedPairPreflightPercent", 75);
        profile.put("minimumOverallStrictAccuracy", 0.8);
        profile.put("minimumFinalDecisionCompletion", 0.8);
        profile.put("minimumImplicitPositiveRecall", 1.0);
        return slice;
    }
}
