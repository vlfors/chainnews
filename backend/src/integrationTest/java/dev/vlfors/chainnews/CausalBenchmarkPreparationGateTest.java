package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkPreparationGateTest {

    @Test
    void assignedUnassignedAndRetainedMentionsCompletePreparation() {
        var actualLiveDistribution = new CausalBenchmarkPreparationGate.MentionReadiness(35, 35, 35, 22, 8, 5, 0);

        assertThat(actualLiveDistribution.terminalMentions()).isEqualTo(35);
        assertThat(CausalBenchmarkPreparationGate.resolutionReady(actualLiveDistribution, 0))
                .isTrue();
    }

    @Test
    void incompleteOrTechnicalResolutionCannotOpenPaidAnalysis() {
        var missingTerminalState = new CausalBenchmarkPreparationGate.MentionReadiness(35, 35, 35, 22, 7, 5, 0);
        var technicalBlock = new CausalBenchmarkPreparationGate.MentionReadiness(35, 35, 35, 22, 7, 5, 1);

        assertThat(CausalBenchmarkPreparationGate.resolutionReady(missingTerminalState, 0))
                .isFalse();
        assertThat(CausalBenchmarkPreparationGate.resolutionReady(technicalBlock, 0))
                .isFalse();
        assertThat(CausalBenchmarkPreparationGate.resolutionReady(missingTerminalState, 1))
                .isFalse();
    }

    @Test
    void overlappingTerminalAccountingIsRejected() {
        var inconsistent = new CausalBenchmarkPreparationGate.MentionReadiness(35, 35, 35, 22, 9, 5, 0);

        assertThat(CausalBenchmarkPreparationGate.terminalAccountingInvalid(inconsistent))
                .isTrue();
        assertThat(CausalBenchmarkPreparationGate.resolutionReady(inconsistent, 0))
                .isFalse();
    }

    @Test
    void drainedPreparationWithMissingPropositionBindingIsStalled() {
        assertThat(CausalBenchmarkPreparationGate.propositionBindingsStalled(6, 4, 0, 0, 0))
                .isTrue();
        assertThat(CausalBenchmarkPreparationGate.propositionBindingsStalled(6, 6, 0, 0, 0))
                .isFalse();
        assertThat(CausalBenchmarkPreparationGate.propositionBindingsStalled(6, 4, 0, 1, 0))
                .isFalse();
        assertThat(CausalBenchmarkPreparationGate.propositionBindingsStalled(6, 4, 1, 0, 0))
                .isFalse();
    }
}
