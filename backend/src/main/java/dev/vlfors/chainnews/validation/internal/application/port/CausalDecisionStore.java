package dev.vlfors.chainnews.validation.internal.application.port;

import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisReconciliation;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RevisionReason;

import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

/** Inbox, hypothesis registry, decisions and relation state; callers own the transaction. */
public interface CausalDecisionStore {
    record OpenHypothesisAdvance(boolean accepted, UUID priorAnalysisId) {}

    enum OpenHypothesisState {
        DECISION,
        INVALIDATED
    }

    record Registration(
            UUID hypothesisId, boolean hypothesisCreated, boolean discoveryCreated, boolean materialChanged) {
        public Registration(UUID hypothesisId, boolean hypothesisCreated, boolean discoveryCreated) {
            this(hypothesisId, hypothesisCreated, discoveryCreated, false);
        }
    }

    /** False when the transport message was already processed. */
    boolean acceptMessage(UUID messageId, String messageType, Instant now);

    void recordInboxOutcome(UUID messageId, String outcome);

    /**
     * Orders decisions and invalidations for one open hypothesis. A same-version invalidation may follow its
     * decision; a delayed same-version decision may not resurrect an invalidated generation.
     */
    default OpenHypothesisAdvance advanceOpenHypothesis(
            UUID openHypothesisId, long hypothesisVersion, UUID analysisId, OpenHypothesisState state, Instant now) {
        return new OpenHypothesisAdvance(true, null);
    }

    /** Get-or-create of the hypothesis by business identity plus an idempotent discovery. */
    Registration registerDiscovery(HypothesisIdentity identity, CandidateDiscovery discovery, Instant now);

    /** Revokes an active projection when a newer material generation was registered. */
    default RelationLifecycle.Transition revokeForMaterialChange(UUID hypothesisId, Instant now) {
        return RelationLifecycle.Transition.none();
    }

    Optional<RelationHypothesis> findHypothesis(UUID hypothesisId);

    /** Row lock serializing all decisions of one hypothesis. */
    Optional<RelationHypothesis> lockHypothesis(UUID hypothesisId);

    Optional<CausalDecision> findDecision(
            UUID analysisId,
            String verificationPolicyVersion,
            String scoringPolicyVersion,
            String decisionPolicyVersion);

    Optional<CausalDecision> findDecision(UUID decisionId);

    /** Current LLM accepts that were committed while relation publication was in shadow mode. */
    default List<UUID> currentShadowAcceptDecisionIds(int limit) {
        return List.of();
    }

    /**
     * REL-59: records a new analysis of a hypothesis whose latest decision was final — revised with its reasons,
     * or kept. Idempotent per analysis.
     */
    default void recordRevision(
            UUID hypothesisId,
            UUID priorDecisionId,
            UUID analysisId,
            boolean revised,
            List<RevisionReason> reasons,
            Instant recordedAt) {}

    /** REL-56: the latest REJECT made on a model review for this hypothesis, if any. */
    default Optional<CausalDecision> latestModelReject(UUID hypothesisId) {
        return Optional.empty();
    }

    boolean analysisDecided(UUID hypothesisId, UUID analysisId);

    /** Current version (active or revoked) of a relation by its id. */
    Optional<EventRelation> findRelation(UUID relationId);

    /** Current version (active or revoked) of the hypothesis relation. */
    Optional<EventRelation> currentRelation(UUID hypothesisId);

    /** True only for the reviewed relation version withdrawn because its evidence changed. */
    default boolean revokedForMaterialChange(UUID relationId, long relationVersion) {
        return false;
    }

    /**
     * Serializes topology-changing activations and reports whether adding {@code source -> target}
     * would close a directed cycle in the current active graph. Callers own the transaction so the
     * acquired database lock is held through the subsequent decision/relation commit.
     */
    default boolean activationWouldCreateCycle(UUID sourceEventId, UUID targetEventId) {
        return false;
    }

    /**
     * Attaches the analysis to its exact pre-registered discovery. Returns false when the discovery
     * does not exist or is already attached to another immutable analysis.
     */
    boolean attachAnalysis(UUID hypothesisId, CandidateDiscovery discovery, UUID analysisId);

    /** Evidence refs, report, decision, hypothesis state and relation version in one transaction. */
    void commitDecision(CausalDecision decision, RelationLifecycle.Transition transition, Instant now);

    /** Publishes the relation of an already persisted shadow ACCEPT without duplicating its model review. */
    default void materializeAcceptedRelation(
            CausalDecision decision, RelationLifecycle.Transition transition, Instant now) {
        throw new UnsupportedOperationException("shadow relation materialization is not supported");
    }

    /**
     * Same commit. {@code statedEvidenceLevel} is the final verdict's level; null keeps the legacy
     * derivation from the verification report.
     */
    default void commitDecision(
            CausalDecision decision, RelationLifecycle.Transition transition, Instant now, String statedEvidenceLevel) {
        commitDecision(decision, transition, now);
    }

    /** Get-or-create of a hypothesis without a discovery, e.g. for a reconciled canonical pair. */
    Registration ensureHypothesis(HypothesisIdentity identity, Instant now);

    /** False when this reconciliation was already recorded. */
    boolean recordReconciliation(HypothesisReconciliation reconciliation);

    /** Appends a relation version outside of a decision, e.g. a revocation by reconciliation. */
    void appendRelationVersion(EventRelation version, String cause, Instant now);

    boolean bootstrapCompleted();

    void markBootstrapCompleted(Instant now);
}
