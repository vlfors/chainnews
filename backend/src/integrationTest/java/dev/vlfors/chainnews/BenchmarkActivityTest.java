package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BenchmarkActivityTest {
    @Test
    void versionedRegistryCannotOmitTheOpenEndpointPipeline() {
        assertThat(BenchmarkActivity.VERSION).isEqualTo("benchmark-activity-v4-review-application");
        assertThat(BenchmarkActivity.registeredStages())
                .containsExactly(
                        "OUTBOX",
                        "LEGACY_ANALYSIS",
                        "LEGACY_REVIEW",
                        "REVIEW_APPLICATION",
                        "CANDIDATE_REFRESH",
                        "IMPACT_SIGNATURE",
                        "OPEN_HYDRATION",
                        "OPEN_ANALYSIS",
                        "OPEN_REVIEW");
    }
}
