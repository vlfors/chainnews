package dev.vlfors.chainnews.candidates.internal.application.generation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateRemovalReasonTest {
    @Test
    void prefersVersionThenConfigThenRankThenEligibility() {
        assertThat(CandidateRemovalReason.of(true, true, true)).isEqualTo("SEARCH_VERSION_CHANGED");
        assertThat(CandidateRemovalReason.of(false, true, true)).isEqualTo("CONFIG_CHANGED");
        assertThat(CandidateRemovalReason.of(false, false, true)).isEqualTo("RANK_DISPLACED");
        assertThat(CandidateRemovalReason.of(false, false, false)).isEqualTo("NO_LONGER_ELIGIBLE");
    }
}
