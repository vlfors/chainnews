package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;

import java.util.List;
import java.util.Optional;

/** Final PostgreSQL-backed topology gate before a decision may activate a new causal edge. */
final class CausalGraphActivationGuard {
    static final String VERSION = "causal-graph-cycle-guard-v1";

    record Result(CausalDecision decision, RelationLifecycle.Transition transition, boolean cycleBlocked) {}

    private CausalGraphActivationGuard() {}

    static Result prepare(
            CausalDecisionStore store,
            Optional<EventRelation> current,
            CausalDecision decision,
            RelationHypothesis hypothesis,
            boolean lifecycleEnabled) {
        var transition = lifecycleEnabled
                ? RelationLifecycle.apply(current, decision, hypothesis)
                : RelationLifecycle.Transition.none();
        return checkCycle(store, decision, hypothesis, transition);
    }

    static Result prepareOpenAcceptance(
            CausalDecisionStore store,
            Optional<EventRelation> current,
            CausalDecision decision,
            RelationHypothesis hypothesis,
            boolean publicationEnabled,
            boolean mayReplaceCurrent) {
        var transition = publicationEnabled
                ? RelationLifecycle.applyOpenAcceptance(current, decision, hypothesis, mayReplaceCurrent)
                : RelationLifecycle.Transition.none();
        return checkCycle(store, decision, hypothesis, transition);
    }

    private static Result checkCycle(
            CausalDecisionStore store,
            CausalDecision decision,
            RelationHypothesis hypothesis,
            RelationLifecycle.Transition transition) {
        if (transition.change() != RelationLifecycle.Change.ACCEPTED
                || !store.activationWouldCreateCycle(
                        hypothesis.identity().sourceEventId(),
                        hypothesis.identity().targetEventId())) {
            return new Result(decision, transition, false);
        }
        return new Result(deferred(decision), RelationLifecycle.Transition.none(), true);
    }

    private static CausalDecision deferred(CausalDecision decision) {
        return new CausalDecision(
                decision.decisionId(),
                decision.decisionVersion(),
                decision.hypothesisId(),
                decision.analysisId(),
                decision.candidateId(),
                decision.targetGeneration(),
                DecisionOutcome.DEFER,
                decision.recommendedRelationType(),
                null,
                decision.authority(),
                decision.verificationReport(),
                decision.supportProfile(),
                List.of(ReasonCode.GRAPH_CYCLE_DETECTED),
                decision.verificationPolicyVersion(),
                decision.scoringPolicyVersion(),
                decision.decisionPolicyVersion(),
                ValidationFingerprint.sha256(String.join(
                        "|",
                        decision.inputFingerprint(),
                        VERSION,
                        decision.hypothesisId().toString())),
                decision.decidedAt(),
                decision.reviewId());
    }
}
