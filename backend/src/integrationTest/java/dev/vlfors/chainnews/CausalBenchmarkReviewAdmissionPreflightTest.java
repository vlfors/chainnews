package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkReviewAdmissionPreflightTest {
    @Test
    void passesOnlyWhenEveryPersistedAdmissionInvariantHolds() {
        assertThat(CausalBenchmarkReviewAdmissionPreflight.evaluate(
                        0, 0, 0, 0, 0, Map.of("PRIMARY:100:luna-escalation-v1", 2L)))
                .containsEntry("outcome", "PASSED");

        var failed = CausalBenchmarkReviewAdmissionPreflight.evaluate(1, 2, 3, 4, 5, Map.of());

        assertThat(failed).containsEntry("outcome", "FAILED");
        @SuppressWarnings("unchecked")
        var problems = (List<String>) failed.get("problems");
        assertThat(problems)
                .containsExactly(
                        "ACTIVE_V4_STRONG_UNDETERMINED",
                        "REVIEW_WITHOUT_ANALYSIS_DETAIL",
                        "UNEXPECTED_ADMISSION_POLICY",
                        "DUPLICATE_LOGICAL_REVIEW",
                        "PRONOUN_PROVISIONAL_ANCHOR");
    }
}
