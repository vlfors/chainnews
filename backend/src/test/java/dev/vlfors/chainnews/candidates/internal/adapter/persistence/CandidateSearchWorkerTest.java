package dev.vlfors.chainnews.candidates.internal.adapter.persistence;

import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateConfigurationSnapshot;
import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateSearchProperties;
import dev.vlfors.chainnews.candidates.internal.adapter.configuration.CandidateWorkerGate;
import dev.vlfors.chainnews.candidates.internal.application.generation.GenerateCandidateTarget;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateDirtyTargetStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CandidateSearchWorkerTest {
    @Test
    void fencedWorkerReleasesTheClaimAndStopsClaiming() {
        var dirty = mock(CandidateDirtyTargetStore.class);
        var generator = mock(GenerateCandidateTarget.class);
        var config = mock(CandidateConfigurationSnapshot.class);
        var properties = mock(CandidateSearchProperties.class);
        var transactions = mock(TransactionTemplate.class);
        var telemetry = mock(CandidateSearchTelemetry.class);
        var target = new CandidateDirtyTargetStore.DirtyTarget(new UUID(0, 91), 4);
        when(config.properties()).thenReturn(properties);
        when(properties.enabled()).thenReturn(true);
        when(dirty.claim(10)).thenReturn(List.of(target));
        when(generator.execute(target.targetEventId(), target.dirtyRevision()))
                .thenThrow(new CandidateWorkerFencedException("fenced"));
        doAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    var callback = (Consumer<TransactionStatus>) invocation.getArgument(0);
                    callback.accept(null);
                    return null;
                })
                .when(transactions)
                .executeWithoutResult(ArgumentMatchers.any());
        var gate = new CandidateWorkerGate();
        gate.admit();
        var worker = new CandidateSearchWorker(dirty, generator, config, transactions, telemetry, gate);

        worker.run();
        worker.run();

        verify(dirty).release(target.targetEventId(), target.dirtyRevision());
        verify(dirty, times(1)).claim(10);
        verify(telemetry).fencedWorker();
        assertThat(gate.fenced()).isTrue();
    }

    @Test
    void aDuplicateKeyIsTerminalAndATransientFailureRetriesUntilTheCap() {
        var dirty = mock(CandidateDirtyTargetStore.class);
        var generator = mock(GenerateCandidateTarget.class);
        var config = mock(CandidateConfigurationSnapshot.class);
        var properties = mock(CandidateSearchProperties.class);
        var transactions = mock(TransactionTemplate.class);
        when(config.properties()).thenReturn(properties);
        when(properties.enabled()).thenReturn(true);
        doAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    var callback = (Consumer<TransactionStatus>) invocation.getArgument(0);
                    callback.accept(null);
                    return null;
                })
                .when(transactions)
                .executeWithoutResult(any());
        var gate = new CandidateWorkerGate();
        gate.admit();
        var duplicate = new CandidateDirtyTargetStore.DirtyTarget(new UUID(0, 91), 4, 0);
        when(dirty.claim(10)).thenReturn(List.of(duplicate));
        when(generator.execute(duplicate.targetEventId(), duplicate.dirtyRevision()))
                .thenThrow(new DuplicateKeyException(
                        "duplicate key",
                        new SQLException(
                                "duplicate key value violates unique constraint \"candidate_selection_results_pkey\"",
                                "23505")));
        var worker = new CandidateSearchWorker(
                dirty, generator, config, transactions, mock(CandidateSearchTelemetry.class), gate);

        worker.run();

        verify(dirty)
                .terminal(
                        duplicate.targetEventId(), duplicate.dirtyRevision(), "23505:candidate_selection_results_pkey");
        verify(dirty, never()).failed(any(), anyLong(), any());

        var transientTarget = new CandidateDirtyTargetStore.DirtyTarget(new UUID(0, 92), 2, 0);
        when(dirty.claim(10)).thenReturn(List.of(transientTarget));
        when(generator.execute(transientTarget.targetEventId(), transientTarget.dirtyRevision()))
                .thenThrow(new IllegalStateException("timeout"));
        worker.run();
        verify(dirty).failed(transientTarget.targetEventId(), transientTarget.dirtyRevision(), "IllegalStateException");

        var exhausted = new CandidateDirtyTargetStore.DirtyTarget(new UUID(0, 93), 3, 2);
        when(dirty.claim(10)).thenReturn(List.of(exhausted));
        when(generator.execute(exhausted.targetEventId(), exhausted.dirtyRevision()))
                .thenThrow(new IllegalStateException("timeout"));
        worker.run();
        verify(dirty)
                .terminal(eq(exhausted.targetEventId()), eq(exhausted.dirtyRevision()), eq("IllegalStateException"));
    }

    @Test
    void workerDoesNotClaimBeforeStartupVerifiedTheConfiguration() {
        var dirty = mock(CandidateDirtyTargetStore.class);
        var config = mock(CandidateConfigurationSnapshot.class);
        var properties = mock(CandidateSearchProperties.class);
        when(config.properties()).thenReturn(properties);
        when(properties.enabled()).thenReturn(true);
        var worker = new CandidateSearchWorker(
                dirty,
                mock(GenerateCandidateTarget.class),
                config,
                mock(TransactionTemplate.class),
                mock(CandidateSearchTelemetry.class),
                new CandidateWorkerGate());

        worker.run();

        verify(dirty, never()).claim(anyInt());
    }
}
