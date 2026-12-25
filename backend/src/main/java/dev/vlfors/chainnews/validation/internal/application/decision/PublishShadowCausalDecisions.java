package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;

import java.util.Optional;
import java.util.UUID;

/** Explicit, idempotent promotion of current shadow ACCEPT decisions after production edges are enabled. */
public final class PublishShadowCausalDecisions {
    public record Result(int matched, int published, int cycleDeferred, int stale, boolean remaining) {}

    private enum Outcome {
        PUBLISHED,
        CYCLE_DEFERRED,
        STALE
    }

    private final CausalDecisionStore store;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;

    public PublishShadowCausalDecisions(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock) {
        this.store = store;
        this.publisher = publisher;
        this.transactions = transactions;
        this.clock = clock;
    }

    public Result publish(int limit, UUID correlationId) {
        if (limit < 1 || limit > 1_000) throw new IllegalArgumentException("limit must be within 1..1000");
        if (correlationId == null) throw new IllegalArgumentException("correlationId must not be null");
        var ids = store.currentShadowAcceptDecisionIds(limit + 1);
        var selected = ids.stream().limit(limit).toList();
        var published = 0;
        var cycleDeferred = 0;
        var stale = 0;
        for (var id : selected) {
            var outcome = transactions.inTransaction(() -> publishOne(id, correlationId));
            switch (outcome) {
                case PUBLISHED -> published++;
                case CYCLE_DEFERRED -> cycleDeferred++;
                case STALE -> stale++;
            }
        }
        return new Result(selected.size(), published, cycleDeferred, stale, ids.size() > limit);
    }

    private Outcome publishOne(UUID decisionId, UUID correlationId) {
        var shadow = store.findDecision(decisionId).orElse(null);
        if (shadow == null
                || shadow.outcome() != DecisionOutcome.ACCEPT
                || !PublishOpenCausalDecision.DECISION_VERSION.equals(shadow.decisionPolicyVersion())) {
            return Outcome.STALE;
        }
        var hypothesis = store.lockHypothesis(shadow.hypothesisId()).orElse(null);
        if (hypothesis == null || !decisionId.equals(hypothesis.latestDecisionId())) return Outcome.STALE;
        if (store.currentRelation(hypothesis.hypothesisId()).isPresent()) return Outcome.STALE;

        var now = clock.now();
        var activation = CausalGraphActivationGuard.prepare(store, Optional.empty(), shadow, hypothesis, true);
        if (activation.cycleBlocked()) return Outcome.CYCLE_DEFERRED;
        var relation = activation.transition().version();
        if (relation != null) {
            store.materializeAcceptedRelation(shadow, activation.transition(), now);
            publisher.relationChanged(RelationLifecycle.Change.ACCEPTED, relation, correlationId);
            return Outcome.PUBLISHED;
        }
        return Outcome.CYCLE_DEFERRED;
    }
}
