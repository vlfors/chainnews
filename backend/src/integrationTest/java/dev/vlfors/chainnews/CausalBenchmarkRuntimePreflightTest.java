package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkRuntimePreflightTest {
    private final JsonNode set = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());

    private void setRuntimeLimits() {
        // The implicit profile sets coverage thresholds only. Exercise count warnings independently.
        ((ObjectNode) set.path("diagnosticProfile"))
                .put("maxRuntimeMentions", 61)
                .put("maxRuntimeCanonicalEvents", 60);
    }

    @Test
    void tenUniqueResolvedPairsPassWithoutInventingLimitsForTheImplicitProfile() {
        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutionsWithAmbiguousCauses(0), 61, 60);

        assertThat(report).containsEntry("outcome", "PASSED").containsEntry("uniqueRuntimePairs", 10);
        assertThat(report.get("warnings")).asList().isEmpty();
        assertThat(report.get("problems")).asList().isEmpty();
    }

    @Test
    void conflictingCanonicalPairFailsWhileRuntimeCountsRemainDiagnostic() {
        setRuntimeLimits();
        var resolutions = StreamSupport.stream(set.path("pairs").spliterator(), false)
                .map(pair -> {
                    var conflict = pair.path("id").asString().equals("I01")
                            || pair.path("id").asString().equals("U01");
                    var cause = conflict ? "same-cause" : "c-" + pair.path("id").asString();
                    var effect =
                            conflict ? "same-effect" : "e-" + pair.path("id").asString();
                    return new CausalBenchmarkRuntimePreflight.PairResolution(
                            pair.path("id").asString(),
                            pair.path("expectedDecision").asString(),
                            List.of(cause),
                            List.of(effect),
                            null,
                            null);
                })
                .toList();

        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 62, 61);

        assertThat(report).containsEntry("outcome", "FAILED");
        assertThat(report.get("problems"))
                .asList()
                .anyMatch(problem -> "CONFLICTING_EXPECTED_DECISIONS".equals(((Map<?, ?>) problem).get("code")))
                .noneMatch(problem ->
                        String.valueOf(((Map<?, ?>) problem).get("code")).startsWith("RUNTIME_"));
        var warningCodes = ((List<?>) report.get("warnings"))
                .stream()
                        .map(item -> String.valueOf(((Map<?, ?>) item).get("code")))
                        .toList();
        assertThat(warningCodes)
                .containsExactly("RUNTIME_MENTION_COUNT_ABOVE_DESIGN", "RUNTIME_EVENT_COUNT_ABOVE_DESIGN");
        assertThat(report).containsEntry("runtimeTheoreticalDirectedEventPairs", 3660L);
    }

    @Test
    void preferredSourceClaimPairDisambiguatesExtraCanonicalMatches() {
        var resolutions = StreamSupport.stream(set.path("pairs").spliterator(), false)
                .map(pair -> new CausalBenchmarkRuntimePreflight.PairResolution(
                        pair.path("id").asString(),
                        pair.path("expectedDecision").asString(),
                        List.of("wrong", "c-" + pair.path("id").asString()),
                        List.of("wrong", "e-" + pair.path("id").asString()),
                        "c-" + pair.path("id").asString(),
                        "e-" + pair.path("id").asString()))
                .toList();

        assertThat(CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 61, 60))
                .containsEntry("outcome", "PASSED");
    }

    @Test
    void exactEndpointFromTheDesignatedArticleWinsOverACrossArticleRestatement() {
        var resolutions = StreamSupport.stream(set.path("pairs").spliterator(), false)
                .map(pair -> {
                    var id = pair.path("id").asString();
                    return new CausalBenchmarkRuntimePreflight.PairResolution(
                            id,
                            pair.path("expectedDecision").asString(),
                            List.of("restated-cause-" + id, "primary-cause-" + id),
                            List.of("restated-effect-" + id, "primary-effect-" + id),
                            List.of("primary-cause-" + id),
                            List.of("primary-effect-" + id),
                            null,
                            null);
                })
                .toList();

        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 61, 60);

        assertThat(report).containsEntry("outcome", "PASSED");
        assertThat(report.get("resolvedPairs"))
                .asList()
                .allSatisfy(
                        item -> assertThat(((Map<?, ?>) item).get("runtimePair").toString())
                                .contains("primary-cause-")
                                .contains(">primary-effect-"));
    }

    @Test
    void twoUnresolvedPairsRemainDeviationsAtTheInclusiveEightyPercentThreshold() {
        var resolutions = resolutionsWithAmbiguousCauses(2);

        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 61, 60);

        assertThat(report)
                .containsEntry("outcome", "PASSED")
                .containsEntry("resolvedPairCount", 8)
                .containsEntry("resolvedPairCoverage", 0.8)
                .containsEntry("minimumResolvedPairCoverage", 0.8);
        assertThat(report.get("problems")).asList().isEmpty();
        assertThat(report.get("deviations"))
                .asList()
                .anyMatch(item -> "UNRESOLVED_GOLD_PAIRS".equals(((Map<?, ?>) item).get("code")))
                .filteredOn(item -> "AMBIGUOUS_CAUSE_ENDPOINT".equals(((Map<?, ?>) item).get("code")))
                .hasSize(2);
    }

    @Test
    void unresolvedCoverageBelowEightyPercentStillFailsClosed() {
        var resolutions = resolutionsWithAmbiguousCauses(3);

        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 61, 60);

        assertThat(report)
                .containsEntry("outcome", "FAILED")
                .containsEntry("resolvedPairCount", 7)
                .containsEntry("resolvedPairCoverage", 0.7);
        assertThat(report.get("problems"))
                .asList()
                .anyMatch(item -> "RESOLVED_PAIR_COVERAGE_BELOW_THRESHOLD".equals(((Map<?, ?>) item).get("code")));
    }

    @Test
    void aUniqueUnboundMentionEndpointPassesPreflight() {
        var resolutions = StreamSupport.stream(set.path("pairs").spliterator(), false)
                .map(pair -> {
                    var id = pair.path("id").asString();
                    return new CausalBenchmarkRuntimePreflight.PairResolution(
                            id,
                            pair.path("expectedDecision").asString(),
                            List.of("mention:c-" + id),
                            List.of("mention:e-" + id),
                            null,
                            null);
                })
                .toList();

        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 20, 0);

        assertThat(report).containsEntry("outcome", "PASSED").containsEntry("uniqueRuntimePairs", 10);
        assertThat(report.get("resolvedPairs"))
                .asList()
                .allSatisfy(
                        item -> assertThat(((Map<?, ?>) item).get("runtimePair").toString())
                                .contains("mention:"));
    }

    @Test
    void aPreferredEndpointOutsideTheMatchedCandidatesFailsClosed() {
        var resolutions = StreamSupport.stream(set.path("pairs").spliterator(), false)
                .map(pair -> {
                    var id = pair.path("id").asString();
                    return new CausalBenchmarkRuntimePreflight.PairResolution(
                            id,
                            pair.path("expectedDecision").asString(),
                            List.of("c-" + id),
                            List.of("e-" + id),
                            "outside-" + id,
                            "e-" + id);
                })
                .toList();

        var report = CausalBenchmarkRuntimePreflight.evaluate(set, resolutions, 61, 60);

        assertThat(report).containsEntry("outcome", "FAILED");
        assertThat(report.get("problems"))
                .asList()
                .anyMatch(item -> "PREFERRED_CAUSE_ENDPOINT_OUTSIDE_MATCHES".equals(((Map<?, ?>) item).get("code")));
    }

    private List<CausalBenchmarkRuntimePreflight.PairResolution> resolutionsWithAmbiguousCauses(int ambiguousPairs) {
        var resolutions = new ArrayList<CausalBenchmarkRuntimePreflight.PairResolution>();
        var index = 0;
        for (var pair : set.path("pairs")) {
            var id = pair.path("id").asString();
            var causes = index++ < ambiguousPairs
                    ? List.of("ambiguous-a-" + id, "ambiguous-b-" + id)
                    : List.of("cause-" + id);
            resolutions.add(new CausalBenchmarkRuntimePreflight.PairResolution(
                    id, pair.path("expectedDecision").asString(), causes, List.of("effect-" + id), null, null));
        }
        return List.copyOf(resolutions);
    }
}
