package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static dev.vlfors.chainnews.CausalBenchmarkPairHistoryPreflight.Disposition.*;
import static dev.vlfors.chainnews.CausalBenchmarkPairHistoryPreflight.classify;
import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkPairHistoryPreflightTest {
    private static final UUID HUT8_RELATION = UUID.fromString("a936e7d9-b997-5e69-bb8f-2e32dcd84417");

    @Test
    void revokedHut8PairWithChangedEvaluationIsEligibleForSeparateRevalidation() {
        assertThat(classify(true, history("REVOKED", "MATERIAL_CHANGED", "cd7cda931526", "66db93f4532f")))
                .isEqualTo(REVALIDATE_MATERIAL_CHANGE);
        assertThat(classify(false, history("REVOKED", "MATERIAL_CHANGED", "cd7cda931526", "66db93f4532f")))
                .isEqualTo(INELIGIBLE);
    }

    @Test
    void materialChangeWithUnverifiedFingerprintComparisonRequiresTriage() {
        assertThat(classify(true, history("REVOKED", "MATERIAL_CHANGED", "same", "same")))
                .isEqualTo(COMPARE_MATERIAL);
        assertThat(classify(true, history("REVOKED", "MATERIAL_CHANGED", "old", null)))
                .isEqualTo(COMPARE_MATERIAL);
        assertThat(classify(true, history("REVOKED", "OTHER", "old", "new"))).isEqualTo(PRIOR_HISTORY);
    }

    @Test
    void separatesNewPublishedAndPreviouslyAssessedPairs() {
        assertThat(classify(true, history("ACTIVE", "DECISION", "old", "new"))).isEqualTo(ALREADY_PUBLISHED);
        assertThat(classify(true, new CausalBenchmarkPairHistoryPreflight.History(null, null, null, null, null, true)))
                .isEqualTo(PRIOR_HISTORY);
        assertThat(classify(true, new CausalBenchmarkPairHistoryPreflight.History(null, null, null, null, null, false)))
                .isEqualTo(NEW);
    }

    private static CausalBenchmarkPairHistoryPreflight.History history(
            String status, String cause, String previous, String current) {
        return new CausalBenchmarkPairHistoryPreflight.History(HUT8_RELATION, status, cause, previous, current, true);
    }
}
