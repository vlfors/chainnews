package dev.vlfors.chainnews.validation.internal.domain;

import dev.vlfors.chainnews.validation.internal.ValidationFixtures;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RelationLifecycleTest {
    private final RelationHypothesis hypothesis = ValidationFixtures.hypothesis();

    @Test
    void firstAcceptCreatesVersionOne() {
        var transition = RelationLifecycle.apply(Optional.empty(), accept(UUID.randomUUID(), 1, 1), hypothesis);

        assertThat(transition.change()).isEqualTo(RelationLifecycle.Change.ACCEPTED);
        assertThat(transition.version().relationVersion()).isEqualTo(1);
        assertThat(transition.version().status()).isEqualTo(RelationStatus.ACTIVE);
        assertThat(transition.version().supersedesVersion()).isNull();
        assertThat(transition.version().relationId()).isEqualTo(EventRelation.idOf(hypothesis.hypothesisId()));
    }

    @Test
    void equivalentAcceptIsANoOpAndChangedBasisSupersedes() {
        var analysis = UUID.randomUUID();
        var first = RelationLifecycle.apply(Optional.empty(), accept(analysis, 1, 1), hypothesis)
                .version();

        assertThat(RelationLifecycle.apply(Optional.of(first), accept(analysis, 2, 1), hypothesis)
                        .change())
                .isEqualTo(RelationLifecycle.Change.NONE);
        var newer = RelationLifecycle.apply(Optional.of(first), accept(UUID.randomUUID(), 2, 2), hypothesis);
        assertThat(newer.change()).isEqualTo(RelationLifecycle.Change.SUPERSEDED);
        assertThat(newer.version().relationVersion()).isEqualTo(2);
        assertThat(newer.version().supersedesVersion()).isEqualTo(1);
        assertThat(newer.version().relationId()).isEqualTo(first.relationId());
    }

    @Test
    void deferNeverChangesAnActiveRelation() {
        var active = RelationLifecycle.apply(Optional.empty(), accept(UUID.randomUUID(), 1, 1), hypothesis)
                .version();

        assertThat(RelationLifecycle.apply(
                                Optional.of(active),
                                decision(DecisionOutcome.DEFER, UUID.randomUUID(), 2, 5),
                                hypothesis)
                        .change())
                .isEqualTo(RelationLifecycle.Change.NONE);
    }

    @Test
    void onlyANewerAuthoritativeRejectRevokes() {
        var active = RelationLifecycle.apply(Optional.empty(), accept(UUID.randomUUID(), 1, 3), hypothesis)
                .version();

        assertThat(RelationLifecycle.apply(
                                Optional.of(active),
                                decision(DecisionOutcome.REJECT, UUID.randomUUID(), 2, 2),
                                hypothesis)
                        .change())
                .isEqualTo(RelationLifecycle.Change.NONE);
        var revoked = RelationLifecycle.apply(
                Optional.of(active), decision(DecisionOutcome.REJECT, UUID.randomUUID(), 2, 4), hypothesis);
        assertThat(revoked.change()).isEqualTo(RelationLifecycle.Change.REVOKED);
        assertThat(revoked.version().status()).isEqualTo(RelationStatus.REVOKED);
        assertThat(revoked.version().relationVersion()).isEqualTo(2);
        assertThat(revoked.version().validUntil()).isNotNull();
        assertThat(RelationLifecycle.apply(
                                Optional.empty(), decision(DecisionOutcome.REJECT, UUID.randomUUID(), 1, 1), hypothesis)
                        .change())
                .isEqualTo(RelationLifecycle.Change.NONE);
    }

    @Test
    void acceptAfterRevocationStartsANewActiveVersion() {
        var active = RelationLifecycle.apply(Optional.empty(), accept(UUID.randomUUID(), 1, 1), hypothesis)
                .version();
        var revoked = RelationLifecycle.apply(
                        Optional.of(active), decision(DecisionOutcome.REJECT, UUID.randomUUID(), 2, 2), hypothesis)
                .version();

        var reaccepted = RelationLifecycle.apply(Optional.of(revoked), accept(UUID.randomUUID(), 3, 3), hypothesis);
        assertThat(reaccepted.change()).isEqualTo(RelationLifecycle.Change.ACCEPTED);
        assertThat(reaccepted.version().relationVersion()).isEqualTo(3);
        assertThat(reaccepted.version().supersedesVersion()).isEqualTo(2);
    }

    @Test
    void reconciliationRevokesWithoutANewDecision() {
        var active = RelationLifecycle.apply(Optional.empty(), accept(UUID.randomUUID(), 1, 1), hypothesis)
                .version();

        var transition = RelationLifecycle.revokeForReconciliation(Optional.of(active), ValidationFixtures.NOW);
        assertThat(transition.change()).isEqualTo(RelationLifecycle.Change.REVOKED);
        assertThat(transition.version().decisionId()).isEqualTo(active.decisionId());
        assertThat(RelationLifecycle.revokeForReconciliation(Optional.of(transition.version()), ValidationFixtures.NOW)
                        .change())
                .isEqualTo(RelationLifecycle.Change.NONE);
    }

    private CausalDecision accept(UUID analysisId, long version, long generation) {
        return decision(DecisionOutcome.ACCEPT, analysisId, version, generation);
    }

    private CausalDecision decision(DecisionOutcome outcome, UUID analysisId, long version, long generation) {
        var report = new VerificationReport(
                hypothesis.hypothesisId(),
                analysisId,
                "causal-verification-v1",
                TemporalOutcome.TEMPORAL_CONFIRMED,
                pass(),
                pass(),
                pass(),
                pass(),
                pass(),
                List.of(),
                VerificationReport.Facts.unsupported());
        var profile = new DecisionSupportProfile(1, 1, 1, 1, 1, 0, 0, 0.9, "causal-support-score-v1");
        return new CausalDecision(
                UUID.randomUUID(),
                version,
                hypothesis.hypothesisId(),
                analysisId,
                UUID.randomUUID(),
                generation,
                outcome,
                RelationType.CONTRIBUTES_TO,
                outcome == DecisionOutcome.ACCEPT ? RelationType.CONTRIBUTES_TO : null,
                CausalDecision.Authority.POLICY,
                report,
                profile,
                List.of(ReasonCode.ACCEPTED_CONTRIBUTION_SUPPORTED),
                "causal-verification-v1",
                "causal-support-score-v1",
                "causal-decision-v1",
                ValidationFingerprint.sha256("input"),
                ValidationFixtures.NOW);
    }

    private static CheckResult pass() {
        return CheckResult.of(List.of(), List.of(), List.of());
    }
}
