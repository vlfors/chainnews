package dev.vlfors.chainnews.validation.internal.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Pure lifecycle rules of the accepted relation of one hypothesis. History is append-only: every
 * change is a new version; DEFER and candidate invalidation never change the relation.
 */
public final class RelationLifecycle {
    public enum Change {
        NONE,
        ACCEPTED,
        SUPERSEDED,
        REVOKED
    }

    public record Transition(Change change, EventRelation version) {
        public static Transition none() {
            return new Transition(Change.NONE, null);
        }
    }

    private RelationLifecycle() {}

    /**
     * @param current current version of the hypothesis relation (active or revoked), if any
     */
    public static Transition apply(
            Optional<EventRelation> current, CausalDecision decision, RelationHypothesis hypothesis) {
        var active = current.filter(relation -> relation.status() == RelationStatus.ACTIVE);
        return switch (decision.outcome()) {
            case DEFER -> Transition.none();
            case ACCEPT -> accept(current, active, decision, hypothesis, relation -> authoritative(decision, relation));
            case REJECT ->
                active.filter(relation -> authoritative(decision, relation))
                        .map(relation -> new Transition(
                                Change.REVOKED,
                                version(
                                        relation.relationVersion() + 1,
                                        RelationStatus.REVOKED,
                                        relation.relationType(),
                                        relation.relationVersion(),
                                        decision,
                                        hypothesis,
                                        decision.decidedAt())))
                        .orElse(Transition.none());
        };
    }

    /** The open flow has already checked freshness in its own version sequence. */
    public static Transition applyOpenAcceptance(
            Optional<EventRelation> current,
            CausalDecision decision,
            RelationHypothesis hypothesis,
            boolean mayReplaceCurrent) {
        if (decision.outcome() != DecisionOutcome.ACCEPT) {
            throw new IllegalArgumentException("open activation requires an ACCEPT decision");
        }
        return accept(
                current,
                current.filter(relation -> relation.status() == RelationStatus.ACTIVE),
                decision,
                hypothesis,
                relation -> mayReplaceCurrent);
    }

    private static Transition accept(
            Optional<EventRelation> current,
            Optional<EventRelation> active,
            CausalDecision decision,
            RelationHypothesis hypothesis,
            Predicate<EventRelation> canReplace) {
        var type = decision.acceptedRelationType();
        if (active.isEmpty()) {
            var next = current.map(relation -> relation.relationVersion() + 1).orElse(1L);
            var previous = current.map(EventRelation::relationVersion).orElse(null);
            if (current.isPresent() && !canReplace.test(current.orElseThrow())) return Transition.none();
            return new Transition(
                    Change.ACCEPTED, version(next, RelationStatus.ACTIVE, type, previous, decision, hypothesis, null));
        }
        var relation = active.orElseThrow();
        if (!canReplace.test(relation)) return Transition.none();
        if (relation.relationType() == type && relation.analysisId().equals(decision.analysisId())) {
            return Transition.none();
        }
        return new Transition(
                Change.SUPERSEDED,
                version(
                        relation.relationVersion() + 1,
                        RelationStatus.ACTIVE,
                        type,
                        relation.relationVersion(),
                        decision,
                        hypothesis,
                        null));
    }

    /**
     * Revocation caused by an authoritative Event identity reconciliation: a new REVOKED version
     * that keeps the decision basis of the revoked one; nothing moves to the new hypothesis.
     */
    public static Transition revokeForReconciliation(Optional<EventRelation> current, Instant at) {
        return revokeWithoutDecision(current, at);
    }

    /**
     * Operational revocation without a new decision (identity reconciliation, LLM relation rollback): a new
     * REVOKED version keeps the decision basis of the revoked one, so history shows what was withdrawn.
     */
    public static Transition revokeWithoutDecision(Optional<EventRelation> current, Instant at) {
        return current.filter(relation -> relation.status() == RelationStatus.ACTIVE)
                .map(relation -> new Transition(
                        Change.REVOKED,
                        new EventRelation(
                                relation.relationId(),
                                relation.hypothesisId(),
                                relation.sourceEventId(),
                                relation.targetEventId(),
                                relation.relationType(),
                                RelationStatus.REVOKED,
                                relation.relationVersion() + 1,
                                relation.decisionId(),
                                relation.decisionVersion(),
                                relation.analysisId(),
                                relation.targetGeneration(),
                                relation.supportScore(),
                                relation.scoringPolicyVersion(),
                                relation.decisionPolicyVersion(),
                                at,
                                at,
                                relation.relationVersion())))
                .orElse(Transition.none());
    }

    /** A newer generation, or a re-evaluation of the same analysis, may change the relation. */
    private static boolean authoritative(CausalDecision decision, EventRelation relation) {
        return decision.targetGeneration() > relation.targetGeneration()
                || decision.analysisId().equals(relation.analysisId());
    }

    private static EventRelation version(
            long version,
            RelationStatus status,
            RelationType type,
            Long supersedes,
            CausalDecision decision,
            RelationHypothesis hypothesis,
            Instant validUntil) {
        var identity = hypothesis.identity();
        return new EventRelation(
                EventRelation.idOf(hypothesis.hypothesisId()),
                hypothesis.hypothesisId(),
                identity.sourceEventId(),
                identity.targetEventId(),
                type,
                status,
                version,
                decision.decisionId(),
                decision.decisionVersion(),
                decision.analysisId(),
                decision.targetGeneration(),
                decision.supportProfile().supportScore(),
                decision.scoringPolicyVersion(),
                decision.decisionPolicyVersion(),
                decision.decidedAt(),
                validUntil,
                supersedes);
    }
}
