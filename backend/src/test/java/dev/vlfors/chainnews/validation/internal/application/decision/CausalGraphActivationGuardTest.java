package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.ValidationFixtures;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CausalGraphActivationGuardTest {
    @Test
    void newEdgeThatClosesAPathIsPersistedAsDeferredInsteadOfActivated() {
        var hypothesis = ValidationFixtures.hypothesis();
        var decision = accept(hypothesis.hypothesisId(), UUID.randomUUID(), 1, 1);
        var store = mock(CausalDecisionStore.class);
        when(store.activationWouldCreateCycle(
                        hypothesis.identity().sourceEventId(),
                        hypothesis.identity().targetEventId()))
                .thenReturn(true);

        var result = CausalGraphActivationGuard.prepare(store, Optional.empty(), decision, hypothesis, true);

        assertThat(result.cycleBlocked()).isTrue();
        assertThat(result.transition().change()).isEqualTo(RelationLifecycle.Change.NONE);
        assertThat(result.decision().outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(result.decision().acceptedRelationType()).isNull();
        assertThat(result.decision().reasonCodes()).containsExactly(ReasonCode.GRAPH_CYCLE_DETECTED);
        assertThat(result.decision().inputFingerprint()).isNotEqualTo(decision.inputFingerprint());
    }

    @Test
    void acyclicNewEdgeIsActivated() {
        var hypothesis = ValidationFixtures.hypothesis();
        var decision = accept(hypothesis.hypothesisId(), UUID.randomUUID(), 1, 1);
        var store = mock(CausalDecisionStore.class);

        var result = CausalGraphActivationGuard.prepare(store, Optional.empty(), decision, hypothesis, true);

        assertThat(result.cycleBlocked()).isFalse();
        assertThat(result.decision()).isSameAs(decision);
        assertThat(result.transition().change()).isEqualTo(RelationLifecycle.Change.ACCEPTED);
    }

    @Test
    void supersedingAnExistingEdgeDoesNotRunATopologyCheck() {
        var hypothesis = ValidationFixtures.hypothesis();
        var first = accept(hypothesis.hypothesisId(), UUID.randomUUID(), 1, 1);
        var active =
                RelationLifecycle.apply(Optional.empty(), first, hypothesis).version();
        var next = accept(hypothesis.hypothesisId(), UUID.randomUUID(), 2, 2);
        var store = mock(CausalDecisionStore.class);

        var result = CausalGraphActivationGuard.prepare(store, Optional.of(active), next, hypothesis, true);

        assertThat(result.transition().change()).isEqualTo(RelationLifecycle.Change.SUPERSEDED);
        verify(store, never())
                .activationWouldCreateCycle(
                        hypothesis.identity().sourceEventId(),
                        hypothesis.identity().targetEventId());
    }

    private static CausalDecision accept(UUID hypothesisId, UUID analysisId, long version, long generation) {
        var pass = CheckResult.of(List.of(), List.of(), List.of());
        var report = new VerificationReport(
                hypothesisId,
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
                version,
                hypothesisId,
                analysisId,
                UUID.randomUUID(),
                generation,
                DecisionOutcome.ACCEPT,
                RelationType.CONTRIBUTES_TO,
                RelationType.CONTRIBUTES_TO,
                CausalDecision.Authority.POLICY,
                report,
                profile,
                List.of(ReasonCode.ACCEPTED_CONTRIBUTION_SUPPORTED),
                "verification-v1",
                "scoring-v1",
                "decision-v1",
                ValidationFingerprint.sha256("input|" + analysisId),
                ValidationFixtures.NOW);
    }
}
