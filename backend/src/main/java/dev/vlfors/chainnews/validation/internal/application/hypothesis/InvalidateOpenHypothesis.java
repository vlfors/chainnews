package dev.vlfors.chainnews.validation.internal.application.hypothesis;

import dev.vlfors.chainnews.causality.analysisresults.OpenHypothesisInvalidated;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;

import java.util.Objects;

/** Revokes validation's current relation for a canonical pair whose open material is no longer current. */
public final class InvalidateOpenHypothesis {
    private static final String MESSAGE_TYPE = "CAUSAL_OPEN_HYPOTHESIS_INVALIDATED_V1";

    private final CausalDecisionStore store;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;

    public InvalidateOpenHypothesis(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock) {
        this.store = Objects.requireNonNull(store);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
    }

    public boolean apply(OpenHypothesisInvalidated event) {
        return transactions.inTransaction(() -> {
            var now = clock.now();
            if (!store.acceptMessage(event.messageId(), MESSAGE_TYPE, now)) return false;
            var advance = store.advanceOpenHypothesis(
                    event.openHypothesisId(),
                    event.hypothesisVersion(),
                    null,
                    CausalDecisionStore.OpenHypothesisState.INVALIDATED,
                    now);
            if (!advance.accepted()) {
                store.recordInboxOutcome(event.messageId(), "STALE_OPEN_VERSION");
                return false;
            }
            if (advance.priorAnalysisId() == null) {
                store.recordInboxOutcome(event.messageId(), "NO_PUBLISHED_DECISION");
                return false;
            }
            var hypothesisId = HypothesisIdentity.influence(event.sourceEventId(), event.targetEventId())
                    .hypothesisId();
            if (store.lockHypothesis(hypothesisId).isEmpty()) {
                store.recordInboxOutcome(event.messageId(), "HYPOTHESIS_NOT_REGISTERED");
                return false;
            }
            var current = store.currentRelation(hypothesisId);
            if (current.isEmpty()
                    || !advance.priorAnalysisId().equals(current.orElseThrow().analysisId())) {
                store.recordInboxOutcome(event.messageId(), "SUPERSEDED_RELATION");
                return false;
            }
            var transition = store.revokeForMaterialChange(hypothesisId, now);
            if (transition.change() == RelationLifecycle.Change.REVOKED) {
                publisher.relationChanged(transition.change(), transition.version(), event.correlationId());
                store.recordInboxOutcome(event.messageId(), "REVOKED");
                return true;
            }
            store.recordInboxOutcome(event.messageId(), "NO_ACTIVE_RELATION");
            return false;
        });
    }
}
