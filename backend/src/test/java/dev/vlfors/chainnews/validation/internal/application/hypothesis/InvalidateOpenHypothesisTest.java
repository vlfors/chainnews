package dev.vlfors.chainnews.validation.internal.application.hypothesis;

import dev.vlfors.chainnews.causality.analysisresults.OpenHypothesisInvalidated;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InvalidateOpenHypothesisTest {
    private static final Instant NOW = Instant.parse("2026-11-17T15:00:00Z");

    @Test
    void materialRebindingRevokesTheOldCanonicalPairAndPublishesTheLifecycleChange() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var identity = HypothesisIdentity.influence(source, target);
        var hypothesis = new RelationHypothesis(
                identity.hypothesisId(),
                identity,
                HypothesisStatus.ACTIVE,
                1,
                null,
                0,
                0,
                NOW.minusSeconds(60),
                NOW.minusSeconds(60));
        var revoked = new EventRelation(
                EventRelation.idOf(identity.hypothesisId()),
                identity.hypothesisId(),
                source,
                target,
                RelationType.CONTRIBUTES_TO,
                RelationStatus.REVOKED,
                2,
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                1,
                0.8,
                "score-v1",
                "decision-v1",
                NOW,
                NOW,
                1L);
        var store = mock(CausalDecisionStore.class);
        var publisher = mock(RelationDecisionPublisher.class);
        when(store.acceptMessage(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.eq(NOW)))
                .thenReturn(true);
        var analysisId = revoked.analysisId();
        when(store.advanceOpenHypothesis(
                        ArgumentMatchers.any(),
                        ArgumentMatchers.eq(2L),
                        ArgumentMatchers.isNull(),
                        ArgumentMatchers.eq(CausalDecisionStore.OpenHypothesisState.INVALIDATED),
                        ArgumentMatchers.eq(NOW)))
                .thenReturn(new CausalDecisionStore.OpenHypothesisAdvance(true, analysisId));
        when(store.lockHypothesis(identity.hypothesisId())).thenReturn(Optional.of(hypothesis));
        when(store.currentRelation(identity.hypothesisId())).thenReturn(Optional.of(revoked));
        when(store.revokeForMaterialChange(identity.hypothesisId(), NOW))
                .thenReturn(new RelationLifecycle.Transition(RelationLifecycle.Change.REVOKED, revoked));
        ValidationTransactions transactions = new ValidationTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        var useCase = new InvalidateOpenHypothesis(store, publisher, transactions, () -> NOW);
        var event = new OpenHypothesisInvalidated(
                UUID.randomUUID(),
                UUID.randomUUID(),
                2,
                source,
                target,
                OpenHypothesisInvalidated.Reason.MATERIAL_REBOUND,
                UUID.randomUUID(),
                UUID.randomUUID(),
                NOW,
                1);

        assertThat(useCase.apply(event)).isTrue();

        verify(publisher).relationChanged(RelationLifecycle.Change.REVOKED, revoked, event.correlationId());
        verify(store).recordInboxOutcome(event.messageId(), "REVOKED");
    }
}
