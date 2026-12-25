package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateDirtyTargetStore;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CommonEntityPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CandidateConfigurationActivatorTest {
    private final CandidateConfigurationSnapshot local = CandidateConfigurationSnapshot.create(
            new CandidateSearchProperties(
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
            new CandidateTypePolicy(),
            new CommonEntityPolicy());
    private final CandidateDirtyTargetStore dirtyTargets = mock(CandidateDirtyTargetStore.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final CandidateWorkerGate gate = new CandidateWorkerGate();
    private final CandidateConfigurationActivator activator = new CandidateConfigurationActivator(
            mock(JdbcClient.class), new ObjectMapper(), local, dirtyTargets, transactions, gate);

    @ParameterizedTest
    @EnumSource(
            value = CandidateConfigurationDecision.class,
            names = {"REJECT_OLDER", "REJECT_MISMATCH"})
    void fencedGenerationKeepsThePodRunningButNotReadyAndSkipsTheSweep(CandidateConfigurationDecision decision) {
        when(transactions.execute(any())).thenReturn(decision);

        activator.run(new DefaultApplicationArguments(new String[0]));

        assertThat(gate.fenced()).isTrue();
        assertThat(gate.admitted()).isFalse();
        assertThat(gate.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        verify(dirtyTargets, never()).sweepUnapplied(anyString(), anyInt());
    }

    @ParameterizedTest
    @EnumSource(
            value = CandidateConfigurationDecision.class,
            names = {"UNCHANGED", "ACTIVATE"})
    void verifiedGenerationAdmitsTheWorkerAndSweeps(CandidateConfigurationDecision decision) {
        when(transactions.execute(any())).thenReturn(decision);

        activator.run(new DefaultApplicationArguments(new String[0]));

        assertThat(gate.admitted()).isTrue();
        assertThat(gate.health().getStatus()).isEqualTo(Status.UP);
        verify(dirtyTargets).sweepUnapplied(local.configFingerprint().value(), 250);
    }

    @Test
    void runtimeFencingCannotBeUndoneByALateAdmission() {
        gate.fence();
        gate.admit();

        assertThat(gate.admitted()).isFalse();
        assertThat(gate.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
    }
}
