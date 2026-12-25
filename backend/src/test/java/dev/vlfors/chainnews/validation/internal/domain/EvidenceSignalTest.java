package dev.vlfors.chainnews.validation.internal.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceSignalTest {
    @Test
    void mapsEveryUpstreamSignalExplicitly() {
        assertThat(EvidenceSignal.SOURCE_ASSERTED.evidenceLevel()).isEqualTo(EvidenceLevel.REPORTED);
        assertThat(EvidenceSignal.CROSS_SOURCE_SUPPORTED.evidenceLevel()).isEqualTo(EvidenceLevel.SUPPORTED);
        assertThat(EvidenceSignal.MODEL_ONLY.evidenceLevel()).isEqualTo(EvidenceLevel.HYPOTHESIZED);
    }
}
