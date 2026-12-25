package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateConfigurationDecisionTest {
    @Test
    void distinguishesInsertOlderMismatchUnchangedAndActivate() {
        assertThat(CandidateConfigurationDecision.of(1, "aaa", null, null))
                .isEqualTo(CandidateConfigurationDecision.INSERT);
        assertThat(CandidateConfigurationDecision.of(1, "aaa", 2L, "bbb"))
                .isEqualTo(CandidateConfigurationDecision.REJECT_OLDER);
        assertThat(CandidateConfigurationDecision.of(2, "aaa", 2L, "bbb"))
                .isEqualTo(CandidateConfigurationDecision.REJECT_MISMATCH);
        assertThat(CandidateConfigurationDecision.of(2, "bbb", 2L, "bbb"))
                .isEqualTo(CandidateConfigurationDecision.UNCHANGED);
        assertThat(CandidateConfigurationDecision.of(3, "ccc", 2L, "bbb"))
                .isEqualTo(CandidateConfigurationDecision.ACTIVATE);
    }

    @Test
    void samePolicyVersionWithAnotherDigestConflictsAcrossGenerations() {
        var stored = "candidate-search-v1|type-v1|aaa|entity-v1|bbb|P30D";
        assertThat(CandidateConfigurationDecision.policyConflict(
                        stored, "candidate-search-v1|type-v1|aaa|entity-v1|bbb|P60D"))
                .isFalse();
        assertThat(CandidateConfigurationDecision.policyConflict(
                        stored, "candidate-search-v1|type-v2|ccc|entity-v1|bbb|P30D"))
                .isFalse();
        assertThat(CandidateConfigurationDecision.policyConflict(
                        stored, "candidate-search-v1|type-v1|ccc|entity-v1|bbb|P30D"))
                .isTrue();
        assertThat(CandidateConfigurationDecision.policyConflict(
                        stored, "candidate-search-v1|type-v1|aaa|entity-v1|ddd|P30D"))
                .isTrue();
    }
}
