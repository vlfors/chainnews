package dev.vlfors.chainnews.validation.internal.application.hypothesis;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisReconciliation;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;

import java.util.Objects;
import java.util.UUID;

/**
 * Applies an authoritative canonical Event identity reconciliation without silent reassignment:
 * the old hypothesis keeps its pair, the new canonical pair gets or finds its own hypothesis, the
 * old active relation is revoked by a new version and no ACCEPT is carried over. Until Stage 0
 * publishes a versioned reconciliation event this is a domain use case without a consumer.
 */
public final class ReconcileEventIdentity {
    public record Result(UUID newHypothesisId, boolean recorded, boolean relationRevoked) {}

    public static final String CAUSE = "EVENT_IDENTITY_RECONCILED";

    private final CausalDecisionStore store;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;
    private final ValidationTelemetry telemetry;

    public ReconcileEventIdentity(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry) {
        this.store = Objects.requireNonNull(store);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.telemetry = Objects.requireNonNull(telemetry);
    }

    public Result reconcile(
            UUID oldHypothesisId,
            UUID canonicalSourceEventId,
            UUID canonicalTargetEventId,
            String reason,
            long upstreamEventVersion,
            UUID correlationId) {
        return transactions.inTransaction(() -> {
            var now = clock.now();
            var old = store.lockHypothesis(oldHypothesisId)
                    .orElseThrow(() -> new ValidationContractException("unknown hypothesis to reconcile"));
            var identity = new HypothesisIdentity(
                    canonicalSourceEventId,
                    canonicalTargetEventId,
                    old.identity().relationFamily());
            if (identity.equals(old.identity())) return new Result(old.hypothesisId(), false, false);
            var registration = store.ensureHypothesis(identity, now);
            var recorded = store.recordReconciliation(new HypothesisReconciliation(
                    null, old.hypothesisId(), registration.hypothesisId(), reason, upstreamEventVersion, now));
            if (!recorded) return new Result(registration.hypothesisId(), false, false);
            var transition = RelationLifecycle.revokeForReconciliation(store.currentRelation(old.hypothesisId()), now);
            if (transition.change() == RelationLifecycle.Change.REVOKED) {
                store.appendRelationVersion(transition.version(), CAUSE, now);
                publisher.relationChanged(transition.change(), transition.version(), correlationId);
                telemetry.relation("REVOKED_BY_RECONCILIATION");
            }
            return new Result(
                    registration.hypothesisId(), true, transition.change() == RelationLifecycle.Change.REVOKED);
        });
    }
}
