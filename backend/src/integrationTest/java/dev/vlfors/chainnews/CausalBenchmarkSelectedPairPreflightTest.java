package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkSelectedPairPreflightTest {
    private static final List<CausalBenchmarkSelectedPairPreflight.ExpectedPair> EXPECTED = List.of(
            pair("X01", "ACCEPT", "REVIEW", "a>b"),
            pair("X02", "ACCEPT", "CANDIDATE", "b>c"),
            pair("H08", "DEFER", "CANDIDATE", "c>d"),
            pair("X03", "DEFER", "PATH", "a>d"),
            pair("D01", "NOT_ACCEPT", "EXTRACTION", "d>a"),
            pair("D02", "NOT_ACCEPT", "EXTRACTION", "e>f"));

    @Test
    void passesWhenRequiredPairsAreSelectedAndPathOrIncidentalPairsAreOptional() {
        var report = CausalBenchmarkSelectedPairPreflight.evaluate(
                EXPECTED, Set.of("a>b", "b>c", "c>d", "i>j"), Set.of("i>j"));

        assertThat(report).containsEntry("outcome", "PASSED");
        assertThat(report.get("matchedRequiredPairIds")).asList().containsExactly("X01", "X02", "H08");
    }

    @Test
    void failsOnMissingAndKnownForbiddenPairsWhileUnlabeledPairsAreDiagnostic() {
        var report =
                CausalBenchmarkSelectedPairPreflight.evaluate(EXPECTED, Set.of("a>b", "d>a", "e>f", "x>y"), Set.of());

        assertThat(report).containsEntry("outcome", "FAILED");
        var problemCodes = ((List<?>) report.get("problems"))
                .stream()
                        .map(item -> String.valueOf(((Map<?, ?>) item).get("code")))
                        .toList();
        assertThat(problemCodes)
                .containsExactlyInAnyOrder(
                        "MISSING_REQUIRED_SELECTED_PAIR",
                        "MISSING_REQUIRED_SELECTED_PAIR",
                        "FORBIDDEN_SELECTED_PAIR",
                        "FORBIDDEN_SELECTED_PAIR");
        assertThat(report.get("warnings"))
                .asList()
                .singleElement()
                .satisfies(item -> assertThat(((Map<?, ?>) item).get("code")).isEqualTo("UNLABELED_SELECTED_PAIR"));
    }

    @Test
    void unlabeledPairAloneDoesNotTurnAQualityCheckIntoACountGate() {
        var report =
                CausalBenchmarkSelectedPairPreflight.evaluate(EXPECTED, Set.of("a>b", "b>c", "c>d", "x>y"), Set.of());

        assertThat(report).containsEntry("outcome", "PASSED");
        assertThat(report.get("problems")).asList().isEmpty();
    }

    @Test
    void oneDeviationOutOfFiveStillPassesAtTheOwnerDefinedThreshold() {
        var report =
                CausalBenchmarkSelectedPairPreflight.evaluate(EXPECTED, Set.of("a>b", "b>c", "c>d", "d>a"), Set.of());

        assertThat(report)
                .containsEntry("outcome", "PASSED")
                .containsEntry("matchedExpectationCount", 4)
                .containsEntry("expectedExpectationCount", 5)
                .containsEntry("expectationScorePercent", 80);
        assertThat(report.get("deviations")).asList().singleElement();
        assertThat(report.get("problems")).asList().isEmpty();
    }

    @Test
    void twoDeviationsOutOfFiveFailBelowEightyPercent() {
        var report = CausalBenchmarkSelectedPairPreflight.evaluate(EXPECTED, Set.of("b>c", "c>d", "d>a"), Set.of());

        assertThat(report)
                .containsEntry("outcome", "FAILED")
                .containsEntry("matchedExpectationCount", 3)
                .containsEntry("expectedExpectationCount", 5)
                .containsEntry("expectationScorePercent", 60);
    }

    @Test
    void threeOutOfFourPassAtTheCurrentDatasetThresholdWithoutChangingTheDefault() {
        var fourRequired = List.of(
                pair("P05", "ACCEPT", "REVIEW", "a>b"),
                pair("P06", "ACCEPT", "REVIEW", "b>c"),
                pair("U01", "DEFER", "CANDIDATE", "c>d"),
                pair("U02", "DEFER", "CANDIDATE", "d>e"));

        var report =
                CausalBenchmarkSelectedPairPreflight.evaluate(fourRequired, Set.of("a>b", "b>c", "c>d"), Set.of(), 75);

        assertThat(report)
                .containsEntry("outcome", "PASSED")
                .containsEntry("successThresholdPercent", 75)
                .containsEntry("matchedExpectationCount", 3)
                .containsEntry("expectedExpectationCount", 4)
                .containsEntry("expectationScorePercent", 75);
        assertThat(report.get("deviations")).asList().singleElement();
        assertThat(report.get("problems")).asList().isEmpty();
    }

    @Test
    void selectedHardNegativeMayReachReviewWithoutBecomingASelectionFailure() {
        var optionalNegative = new CausalBenchmarkSelectedPairPreflight.ExpectedPair(
                "N02",
                "NOT_ACCEPT",
                "EXTRACTION",
                Set.of("n>m"),
                CausalBenchmarkSelectedPairPreflight.SelectionExpectation.OPTIONAL);

        var report = CausalBenchmarkSelectedPairPreflight.evaluate(
                List.of(pair("U02", "DEFER", "CANDIDATE", "u>v"), optionalNegative), Set.of("u>v", "n>m"), Set.of());

        assertThat(report)
                .containsEntry("outcome", "PASSED")
                .containsEntry("matchedExpectationCount", 1)
                .containsEntry("expectedExpectationCount", 1);
        assertThat(report.get("deviations")).asList().isEmpty();
        assertThat(report.get("warnings")).asList().isEmpty();
    }

    private static CausalBenchmarkSelectedPairPreflight.ExpectedPair pair(
            String id, String decision, String stage, String alias) {
        return new CausalBenchmarkSelectedPairPreflight.ExpectedPair(id, decision, stage, Set.of(alias));
    }
}
