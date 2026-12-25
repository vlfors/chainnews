package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.causality.analysisresults.CausalEndpointSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.CausalPropositionSnapshot;
import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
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
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PublishOpenCausalDecisionTest {
    private static final Instant NOW = Instant.parse("2026-11-16T18:00:00Z");

    @Test
    void currentResolvedAcceptEntersTheCanonicalRelationLifecycle() {
        var scenario = resolvedAccept();
        when(scenario.store().currentRelation(scenario.identity().hypothesisId()))
                .thenReturn(Optional.empty());

        assertThat(scenario.publish()).isTrue();

        verify(scenario.store())
                .activationWouldCreateCycle(
                        scenario.identity().sourceEventId(), scenario.identity().targetEventId());
        verify(scenario.store()).commitDecision(any(), any(), eq(NOW), eq("REPORTED"));
        verify(scenario.publisher()).relationChanged(eq(RelationLifecycle.Change.ACCEPTED), any(), any());
        verify(scenario.store()).recordInboxOutcome(scenario.messageId(), "PUBLISHED");
    }

    @Test
    void freshOpenVerdictReactivatesMateriallyChangedRelationFromAnIndependentGeneration() {
        var scenario = resolvedAccept();
        var revoked = scenario.canonicalRevocation(NOW.minusSeconds(1));
        when(scenario.store().currentRelation(revoked.hypothesisId())).thenReturn(Optional.of(revoked));
        when(scenario.store().revokedForMaterialChange(revoked.relationId(), revoked.relationVersion()))
                .thenReturn(true);

        assertThat(scenario.publish()).isTrue();

        var version = ArgumentCaptor.forClass(EventRelation.class);
        verify(scenario.publisher()).relationChanged(eq(RelationLifecycle.Change.ACCEPTED), version.capture(), any());
        assertThat(version.getValue()).satisfies(relation -> {
            assertThat(relation.relationId()).isEqualTo(revoked.relationId());
            assertThat(relation.relationVersion()).isEqualTo(3);
            assertThat(relation.supersedesVersion()).isEqualTo(2L);
            assertThat(relation.analysisId()).isEqualTo(scenario.analysisId());
        });
        verify(scenario.store()).recordInboxOutcome(scenario.messageId(), "PUBLISHED");
    }

    @ParameterizedTest
    @CsvSource({"1, true", "-1, false"})
    void staleVerdictOrUnrelatedWithdrawalCannotReactivateACanonicalRelation(
            long revocationOffset, boolean materialChanged) {
        var scenario = resolvedAccept();
        var revoked = scenario.canonicalRevocation(NOW.plusSeconds(revocationOffset));
        when(scenario.store().currentRelation(revoked.hypothesisId())).thenReturn(Optional.of(revoked));
        when(scenario.store().revokedForMaterialChange(revoked.relationId(), revoked.relationVersion()))
                .thenReturn(materialChanged);

        assertThat(scenario.publish()).isFalse();

        verify(scenario.store()).recordInboxOutcome(scenario.messageId(), "RELATION_NOT_ACTIVATED");
        verify(scenario.store(), never()).commitDecision(any(), any(), any(), any());
        verifyNoInteractions(scenario.publisher());
    }

    private static ResolvedAccept resolvedAccept() {
        var sourceEvent = UUID.randomUUID();
        var targetEvent = UUID.randomUUID();
        var source = endpoint(sourceEvent, "ETF_NET_OUTFLOW");
        var target = endpoint(targetEvent, "PRICE_DECLINE");
        var proposition = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "ETF outflows contributed to selling pressure");
        var openHypothesis = CausalHypothesisSnapshot.capture(
                UUID.randomUUID(),
                4,
                source,
                target,
                proposition,
                "EXPLICIT_PROPOSITION",
                Set.of("EXPLICIT_PROPOSITION"),
                Set.of(UUID.randomUUID()));
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                openHypothesis,
                Set.of(
                        source.evidence().getFirst().provenanceFingerprint(),
                        target.evidence().getFirst().provenanceFingerprint()));
        var claimId = proposition.materialFingerprint();
        var reviewId = UUID.randomUUID();
        var detail = new OpenCausalDecisionReader.Decision(
                analysisId,
                openHypothesis.hypothesisId(),
                "TERRA",
                "LLM_ACCEPT",
                "CONTRIBUTES_TO",
                true,
                "PUBLISHABLE",
                true,
                dossier,
                new OpenCausalDecisionReader.Adjudication(
                        reviewId,
                        2,
                        "REPORTED",
                        "FORWARD",
                        List.of(claimId),
                        List.of(claimId),
                        List.of(),
                        List.of(),
                        "COMPATIBLE"),
                NOW);
        var reader = mock(OpenCausalDecisionReader.class);
        var store = mock(CausalDecisionStore.class);
        var publisher = mock(RelationDecisionPublisher.class);
        var identity = HypothesisIdentity.influence(sourceEvent, targetEvent);
        var hypothesis = new RelationHypothesis(
                identity.hypothesisId(), identity, HypothesisStatus.ACTIVE, 1, null, 0, 0, NOW, NOW);
        when(reader.find(analysisId)).thenReturn(Optional.of(detail));
        when(store.acceptMessage(any(), any(), eq(NOW))).thenReturn(true);
        when(store.advanceOpenHypothesis(
                        openHypothesis.hypothesisId(),
                        openHypothesis.hypothesisVersion(),
                        analysisId,
                        CausalDecisionStore.OpenHypothesisState.DECISION,
                        NOW))
                .thenReturn(new CausalDecisionStore.OpenHypothesisAdvance(true, null));
        when(store.ensureHypothesis(identity, NOW))
                .thenReturn(new CausalDecisionStore.Registration(identity.hypothesisId(), true, false));
        when(store.lockHypothesis(identity.hypothesisId())).thenReturn(Optional.of(hypothesis));
        when(store.analysisDecided(identity.hypothesisId(), analysisId)).thenReturn(false);
        ValidationTransactions transactions = new ValidationTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        var useCase = new PublishOpenCausalDecision(reader, store, publisher, transactions, () -> NOW, true);
        return new ResolvedAccept(store, publisher, useCase, identity, analysisId, UUID.randomUUID());
    }

    private record ResolvedAccept(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            PublishOpenCausalDecision useCase,
            HypothesisIdentity identity,
            UUID analysisId,
            UUID messageId) {
        boolean publish() {
            return useCase.apply(messageId, analysisId, UUID.randomUUID());
        }

        EventRelation canonicalRevocation(Instant revokedAt) {
            var hypothesisId = identity.hypothesisId();
            return new EventRelation(
                    EventRelation.idOf(hypothesisId),
                    hypothesisId,
                    identity.sourceEventId(),
                    identity.targetEventId(),
                    RelationType.CAUSES,
                    RelationStatus.REVOKED,
                    2,
                    UUID.randomUUID(),
                    1,
                    UUID.randomUUID(),
                    805,
                    0.8,
                    "canonical-score",
                    "canonical-policy",
                    revokedAt,
                    revokedAt,
                    1L);
        }
    }

    @Test
    void unresolvedMentionEndpointCannotCommitOrPublishAnAcceptedRelation() {
        var source = mentionEndpoint("ETF_NET_OUTFLOW");
        var target = endpoint(UUID.randomUUID(), "PRICE_DECLINE");
        var proposition = CausalPropositionSnapshot.capture(
                CausalPropositionSnapshot.Operator.CONTRIBUTES_TO,
                CausalPropositionSnapshot.Polarity.POSITIVE,
                CausalPropositionSnapshot.Modality.OCCURRED,
                List.of(),
                "ETF outflows contributed to selling pressure");
        var openHypothesis = CausalHypothesisSnapshot.capture(
                UUID.randomUUID(),
                1,
                source,
                target,
                proposition,
                "EXPLICIT_PROPOSITION",
                Set.of("EXPLICIT_PROPOSITION"),
                Set.of(UUID.randomUUID()));
        var analysisId = UUID.randomUUID();
        var dossier = PropositionAwareDossier.capture(
                analysisId,
                openHypothesis,
                Set.of(
                        source.evidence().getFirst().provenanceFingerprint(),
                        target.evidence().getFirst().provenanceFingerprint()));
        var claimId = proposition.materialFingerprint();
        var detail = new OpenCausalDecisionReader.Decision(
                analysisId,
                openHypothesis.hypothesisId(),
                "TERRA",
                "LLM_ACCEPT",
                "CONTRIBUTES_TO",
                true,
                "PUBLISHABLE",
                true,
                dossier,
                new OpenCausalDecisionReader.Adjudication(
                        UUID.randomUUID(),
                        2,
                        "REPORTED",
                        "FORWARD",
                        List.of(claimId),
                        List.of(claimId),
                        List.of(),
                        List.of(),
                        "COMPATIBLE"),
                NOW);
        var reader = mock(OpenCausalDecisionReader.class);
        var store = mock(CausalDecisionStore.class);
        var publisher = mock(RelationDecisionPublisher.class);
        when(reader.find(analysisId)).thenReturn(Optional.of(detail));
        when(store.acceptMessage(any(), any(), eq(NOW))).thenReturn(true);
        when(store.advanceOpenHypothesis(
                        openHypothesis.hypothesisId(),
                        openHypothesis.hypothesisVersion(),
                        analysisId,
                        CausalDecisionStore.OpenHypothesisState.DECISION,
                        NOW))
                .thenReturn(new CausalDecisionStore.OpenHypothesisAdvance(true, null));
        ValidationTransactions transactions = new ValidationTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        var useCase = new PublishOpenCausalDecision(reader, store, publisher, transactions, () -> NOW, true);
        var messageId = UUID.randomUUID();

        assertThat(useCase.apply(messageId, analysisId, UUID.randomUUID())).isFalse();

        verify(store).recordInboxOutcome(messageId, "NOT_PUBLISHABLE");
        verify(store, never()).commitDecision(any(), any(), any(), any());
        verifyNoInteractions(publisher);
    }

    private static CausalEndpointSnapshot endpoint(UUID eventId, String predicate) {
        var fingerprint = ValidationFingerprint.sha256(predicate);
        return CausalEndpointSnapshot.capture(
                UUID.randomUUID(),
                CausalEndpointSnapshot.Kind.EVENT,
                List.of(UUID.randomUUID()),
                eventId,
                1,
                fingerprint,
                fingerprint,
                predicate,
                predicate.replace('_', ' '),
                "OCCURRED",
                List.of(),
                new CausalEndpointSnapshot.Time(null, null, null, "UNKNOWN", fingerprint),
                List.of(new CausalEndpointSnapshot.Evidence(
                        UUID.randomUUID(),
                        "segment-1",
                        predicate,
                        ValidationFingerprint.sha256("evidence|" + predicate))),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", 1, fingerprint)));
    }

    private static CausalEndpointSnapshot mentionEndpoint(String predicate) {
        var fingerprint = ValidationFingerprint.sha256(predicate);
        return CausalEndpointSnapshot.capture(
                UUID.randomUUID(),
                CausalEndpointSnapshot.Kind.MENTION,
                List.of(UUID.randomUUID()),
                null,
                1,
                fingerprint,
                fingerprint,
                predicate,
                predicate.replace('_', ' '),
                "OCCURRED",
                List.of(),
                new CausalEndpointSnapshot.Time(null, null, null, "UNKNOWN", fingerprint),
                List.of(new CausalEndpointSnapshot.Evidence(
                        UUID.randomUUID(),
                        "segment-1",
                        predicate,
                        ValidationFingerprint.sha256("evidence|" + predicate))),
                List.of(new CausalEndpointSnapshot.MaterialVersion("mention", 1, fingerprint)));
    }
}
