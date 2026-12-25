package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.ValidationFixtures;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisStatus;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PublishShadowCausalDecisionsTest {
    private static final Instant PROMOTED_AT = ValidationFixtures.NOW.plusSeconds(60);

    @ParameterizedTest
    @EnumSource(
            value = CausalDecision.Authority.class,
            names = {"POLICY", "LLM"})
    void currentOpenShadowAcceptIsPromotedWithoutAnotherModelCall(CausalDecision.Authority authority) {
        var shadow = shadowAccept(authority);
        var identity = ValidationFixtures.hypothesis().identity();
        var hypothesis = new RelationHypothesis(
                identity.hypothesisId(),
                identity,
                HypothesisStatus.ACCEPTED,
                2,
                shadow.decisionId(),
                1,
                1,
                1,
                ValidationFixtures.NOW,
                ValidationFixtures.NOW);
        var store = mock(CausalDecisionStore.class);
        var publisher = mock(RelationDecisionPublisher.class);
        when(store.currentShadowAcceptDecisionIds(101)).thenReturn(List.of(shadow.decisionId()));
        when(store.findDecision(shadow.decisionId())).thenReturn(Optional.of(shadow));
        when(store.lockHypothesis(shadow.hypothesisId())).thenReturn(Optional.of(hypothesis));
        when(store.currentRelation(shadow.hypothesisId())).thenReturn(Optional.empty());
        ValidationTransactions transactions = new ValidationTransactions() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        var useCase = new PublishShadowCausalDecisions(store, publisher, transactions, () -> PROMOTED_AT);
        var correlationId = UUID.randomUUID();

        var result = useCase.publish(100, correlationId);

        assertThat(result).isEqualTo(new PublishShadowCausalDecisions.Result(1, 1, 0, 0, false));
        verify(store).materializeAcceptedRelation(eq(shadow), any(), eq(PROMOTED_AT));
        verify(publisher).relationChanged(eq(RelationLifecycle.Change.ACCEPTED), any(), eq(correlationId));
    }

    private static CausalDecision shadowAccept(CausalDecision.Authority authority) {
        var hypothesis = ValidationFixtures.hypothesis();
        var analysisId = UUID.randomUUID();
        var pass = CheckResult.of(List.of(), List.of(), List.of());
        var report = new VerificationReport(
                hypothesis.hypothesisId(),
                analysisId,
                "verification-v1",
                TemporalOutcome.TEMPORAL_CONFIRMED,
                pass,
                pass,
                pass,
                pass,
                pass,
                List.of(),
                VerificationReport.Facts.unsupported());
        var profile = new DecisionSupportProfile(1, 1, 1, 1, 1, 0, 0, 0.9, "scoring-v1");
        return new CausalDecision(
                UUID.randomUUID(),
                1,
                hypothesis.hypothesisId(),
                analysisId,
                null,
                1,
                DecisionOutcome.ACCEPT,
                RelationType.CONTRIBUTES_TO,
                RelationType.CONTRIBUTES_TO,
                authority,
                report,
                profile,
                List.of(ReasonCode.ACCEPTED_CONTRIBUTION_SUPPORTED),
                "verification-v1",
                "scoring-v1",
                "open-proposition-publication-v1",
                ValidationFingerprint.sha256("shadow|" + analysisId),
                ValidationFixtures.NOW,
                authority == CausalDecision.Authority.LLM ? UUID.randomUUID() : null);
    }
}
