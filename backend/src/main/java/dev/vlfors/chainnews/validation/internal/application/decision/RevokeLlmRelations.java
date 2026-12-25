package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.ActiveLlmRelationQuery;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Operator rollback of production edges created by Terra/Sol verdicts (RC-11.10). Each active relation whose
 * current decision has LLM authority gets a new REVOKED version and a {@code relation.revoked} notification.
 * No decision is written: the LLM decision stays in history, and people never author ACCEPT/REJECT.
 */
public final class RevokeLlmRelations {
    public static final String CAUSE = "LLM_RELATION_ROLLBACK";
    public static final int MAX_LIMIT = 1_000;

    /** All bounds are optional; {@code decidedTo} is exclusive. */
    public record Filter(UUID reviewId, Instant decidedFrom, Instant decidedTo, int limit) {
        public Filter {
            if (limit <= 0 || limit > MAX_LIMIT)
                throw new IllegalArgumentException("limit must be within 1.." + MAX_LIMIT);
            if (decidedFrom != null && decidedTo != null && !decidedFrom.isBefore(decidedTo)) {
                throw new IllegalArgumentException("decidedFrom must be before decidedTo");
            }
        }

        boolean matches(CausalDecision decision) {
            return decision.authority() == CausalDecision.Authority.LLM
                    && (reviewId == null || reviewId.equals(decision.reviewId()))
                    && (decidedFrom == null || !decision.decidedAt().isBefore(decidedFrom))
                    && (decidedTo == null || decision.decidedAt().isBefore(decidedTo));
        }
    }

    /** {@code remaining} is true when the batch was full, so the operator should call again. */
    public record Result(int matched, int revoked, boolean remaining) {}

    private final ActiveLlmRelationQuery query;
    private final CausalDecisionStore store;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;
    private final ValidationTelemetry telemetry;

    public RevokeLlmRelations(
            ActiveLlmRelationQuery query,
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry) {
        this.query = Objects.requireNonNull(query);
        this.store = Objects.requireNonNull(store);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.telemetry = Objects.requireNonNull(telemetry);
    }

    public Result revoke(Filter filter, UUID correlationId) {
        Objects.requireNonNull(filter);
        var hypotheses = query.activeLlmRelationHypotheses(
                filter.reviewId(), filter.decidedFrom(), filter.decidedTo(), filter.limit());
        var revoked = 0;
        for (var hypothesisId : hypotheses) {
            if (transactions.inTransaction(() -> revokeOne(hypothesisId, filter, correlationId))) revoked++;
        }
        return new Result(hypotheses.size(), revoked, hypotheses.size() == filter.limit());
    }

    /** Re-checked under the hypothesis lock: a concurrent decision may already have changed the relation. */
    private boolean revokeOne(UUID hypothesisId, Filter filter, UUID correlationId) {
        if (store.lockHypothesis(hypothesisId).isEmpty()) return false;
        var current =
                store.currentRelation(hypothesisId).filter(relation -> relation.status() == RelationStatus.ACTIVE);
        if (current.isEmpty()) return false;
        var decision = store.findDecision(current.orElseThrow().decisionId());
        if (decision.isEmpty() || !filter.matches(decision.orElseThrow())) return false;
        var now = clock.now();
        var transition = RelationLifecycle.revokeWithoutDecision(current, now);
        store.appendRelationVersion(transition.version(), CAUSE, now);
        publisher.relationChanged(transition.change(), transition.version(), correlationId);
        telemetry.relation("REVOKED_BY_LLM_ROLLBACK");
        return true;
    }
}
