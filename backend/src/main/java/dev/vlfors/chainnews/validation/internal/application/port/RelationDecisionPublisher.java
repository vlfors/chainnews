package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;

import java.util.UUID;

/** Transactional outbox of decision and relation lifecycle events; payloads carry no evidence text. */
public interface RelationDecisionPublisher {
    void decisionCompleted(
            CausalDecision decision, RelationHypothesis hypothesis, EventRelation relation, UUID correlationId);

    /** {@code relation.accepted/superseded/revoked.v1} with the full safe projection header. */
    void relationChanged(RelationLifecycle.Change change, EventRelation relation, UUID correlationId);

    void relationRejected(CausalDecision decision, RelationHypothesis hypothesis, UUID correlationId);

    /**
     * Requests LLM adjudication of a semantic defer. The consumer retrieves the immutable analysis and
     * verification report by IDs; evidence text is intentionally not placed on the transport payload.
     */
    default void modelReviewRequested(CausalDecision decision, RelationHypothesis hypothesis, UUID correlationId) {}
}
