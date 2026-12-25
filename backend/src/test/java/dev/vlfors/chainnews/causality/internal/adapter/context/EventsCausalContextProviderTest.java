package dev.vlfors.chainnews.causality.internal.adapter.context;

import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.application.port.CausalAnalysisContextProvider;
import dev.vlfors.chainnews.events.causalcontext.CausalAnalysisContextReader;
import dev.vlfors.chainnews.events.causalcontext.CausalEventFacts;
import dev.vlfors.chainnews.events.causalcontext.EventContextRequest;
import dev.vlfors.chainnews.events.causalcontext.EventContextResult;
import dev.vlfors.chainnews.events.causalcontext.EventEvidenceSet;
import dev.vlfors.chainnews.events.causalcontext.EventPairRequest;
import dev.vlfors.chainnews.events.causalcontext.RelationClaimEvidenceSet;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierRequest;
import dev.vlfors.chainnews.events.causalcontext.ReviewerDossierSnapshot;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EventsCausalContextProviderTest {
    @Test
    void loadsContextsAndClaimsThroughOneAtomicDossierCall() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var sourceRequest = new EventContextRequest(source, 1, 1);
        var targetRequest = new EventContextRequest(target, 1, 1);
        var reader = mock(CausalAnalysisContextReader.class);
        when(reader.readDossiers(any())).thenAnswer(invocation -> {
            var request = ((Collection<ReviewerDossierRequest>) invocation.getArgument(0))
                    .iterator()
                    .next();
            return List.of(new ReviewerDossierSnapshot(
                    request,
                    found(sourceRequest),
                    found(targetRequest),
                    new RelationClaimEvidenceSet(new EventPairRequest(source, target), "c".repeat(64), List.of()),
                    List.of(),
                    List.of(),
                    "d".repeat(64),
                    "e".repeat(64)));
        });
        var provider = new EventsCausalContextProvider(reader);
        var request = new CausalAnalysisContextProvider.DossierRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 1, 1));

        var batch = provider.loadDossiers(List.of(request));

        assertThat(batch.contexts()).hasSize(2);
        assertThat(batch.versions()).containsKey(new CausalAnalysisContextProvider.Pair(source, target));
        verify(reader).readDossiers(any());
        verify(reader, never()).read(any());
        verify(reader, never()).findRelationClaims(any());
    }

    @Test
    void finalCommitUsesTheLockingDossierCheck() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var reader = mock(CausalAnalysisContextReader.class);
        when(reader.lockDossiersCurrent(any())).thenReturn(true);
        var provider = new EventsCausalContextProvider(reader);
        var request = new CausalAnalysisContextProvider.DossierRequest(
                new EventVersionKey(source, 1, 1), new EventVersionKey(target, 2, 3));
        var version = new CausalAnalysisContextProvider.DossierVersion(
                request, "d".repeat(64), "e".repeat(64), List.of("evidence"));

        assertThat(provider.lockDossiersCurrent(List.of(version))).isTrue();

        verify(reader).lockDossiersCurrent(ArgumentMatchers.argThat(versions -> {
            var actual = versions.iterator().next();
            return actual.request().source().eventId().equals(source)
                    && actual.request().target().eventId().equals(target)
                    && actual.dossierFingerprint().equals("e".repeat(64));
        }));
    }

    private static EventContextResult found(EventContextRequest request) {
        return new EventContextResult(
                request,
                EventContextResult.Status.FOUND,
                1,
                new CausalEventFacts(
                        request.eventId(), 1, "a".repeat(64), "OTHER", null, null, "UNKNOWN", "OCCURRED", List.of()),
                new EventEvidenceSet(request.eventId(), 1, 1, "b".repeat(64), false, List.of()));
    }
}
