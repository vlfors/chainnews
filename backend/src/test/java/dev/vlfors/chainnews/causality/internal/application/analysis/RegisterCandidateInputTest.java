package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.ActiveCandidateTargetSetBootstrapReader;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTransactions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.READY;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.group;
import static dev.vlfors.chainnews.causality.internal.application.analysis.CausalFixtures.id;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RegisterCandidateInputTest {
    @Test
    void contractErrorOfOneExportedTargetSetDoesNotStopTheBootstrap() {
        var broken = group(id(801), 1, id(811));
        var healthy = group(id(802), 1, id(812));
        var store = mock(CausalAnalysisStore.class);
        var telemetry = mock(CausalityTelemetry.class);
        when(store.registerManifest(eq(broken), any(), any(), any()))
                .thenThrow(new CausalityContractException("same target generation with another payload"));
        when(store.registerManifest(eq(healthy), any(), any(), any()))
                .thenReturn(CausalAnalysisStore.ManifestOutcome.REGISTERED);
        var register = new RegisterCandidateInput(
                store,
                new CausalityTransactions() {
                    @Override
                    public <T> T inTransaction(Supplier<T> work) {
                        return work.get();
                    }
                },
                () -> READY,
                telemetry);
        ActiveCandidateTargetSetBootstrapReader reader =
                (cursor, size) -> new ActiveCandidateTargetSetBootstrapReader.Page(List.of(broken, healthy), null);

        register.bootstrap(reader);

        verify(store)
                .registerManifest(
                        eq(healthy),
                        eq(GroupOrigin.BACKFILL),
                        eq(RegisterCandidateInput.bootstrapMessageId(healthy)),
                        eq(READY));
        verify(telemetry).manifest("REJECTED");
        verify(store).markBootstrapCompleted(READY);
    }
}
