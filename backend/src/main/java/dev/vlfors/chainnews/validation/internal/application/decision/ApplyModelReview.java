package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.ModelReviewApplicationAudit;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceLevel;
import dev.vlfors.chainnews.validation.internal.domain.PublicationState;
import dev.vlfors.chainnews.validation.internal.domain.SchedulingState;
import dev.vlfors.chainnews.validation.internal.domain.SemanticState;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Promotes an immutable Terra/Sol verdict to the next authoritative validation decision version. */
public final class ApplyModelReview {
    public enum ModelOutcome {
        LLM_ACCEPT,
        LLM_REJECT,
        LLM_UNRESOLVED
    }

    public record Input(
            UUID reviewId,
            UUID priorDecisionId,
            UUID hypothesisId,
            ModelOutcome outcome,
            RelationType acceptedRelationType,
            double confidence,
            UUID correlationId) {}

    public enum OperationalOutcome {
        TECHNICAL_BLOCKED(SemanticState.TECHNICAL_BLOCKED, SchedulingState.FAILED),
        PENDING_BUDGET(SemanticState.PENDING, SchedulingState.BUDGET_BLOCKED),
        STALE(SemanticState.PENDING, SchedulingState.SUPERSEDED),
        SUPERSEDED(SemanticState.PENDING, SchedulingState.SUPERSEDED);

        private final SemanticState semanticState;
        private final SchedulingState schedulingState;

        OperationalOutcome(SemanticState semanticState, SchedulingState schedulingState) {
            this.semanticState = semanticState;
            this.schedulingState = schedulingState;
        }
    }

    /**
     * @deprecated v1 activation. Schema 2 uses {@link FinalVerdictActivation#VERSION}.
     */
    @Deprecated
    private static final String POLICY_VERSION = "llm-adjudication-v5";

    private final CausalDecisionStore store;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;
    private final boolean publicationEnabled;
    private final ModelReviewApplicationAudit audit;

    public ApplyModelReview(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            boolean shadowMode,
            ModelReviewApplicationAudit audit) {
        this(store, publisher, transactions, clock, shadowMode, !shadowMode, audit);
    }

    public ApplyModelReview(
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            boolean shadowMode,
            boolean productionEdgesEnabled,
            ModelReviewApplicationAudit audit) {
        this.store = Objects.requireNonNull(store);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.publicationEnabled = !shadowMode && productionEdgesEnabled;
        this.audit = Objects.requireNonNull(audit);
    }

    /** @deprecated Applies a schema-1 review through the lexical gates. Schema 2 uses {@link #applyFinal}. */
    @Deprecated
    public boolean apply(Input input) {
        return transactions.inTransaction(() -> applyInTransaction(input));
    }

    private boolean applyInTransaction(Input input) {
        Objects.requireNonNull(input);
        var prior = store.findDecision(input.priorDecisionId())
                .orElseThrow(() -> new ValidationContractException("model review refers to an unknown decision"));
        if (!prior.hypothesisId().equals(input.hypothesisId())) {
            throw new ValidationContractException("model review decision/hypothesis mismatch");
        }
        var hypothesis = store.lockHypothesis(input.hypothesisId())
                .orElseThrow(() -> new ValidationContractException("model review refers to an unknown hypothesis"));
        if (!prior.decisionId().equals(hypothesis.latestDecisionId())) {
            audit.record(
                    input.reviewId(),
                    hypothesis.hypothesisId(),
                    prior.decisionId(),
                    ModelReviewApplicationAudit.Outcome.STALE,
                    clock.now());
            return false;
        }
        if (prior.targetGeneration() < hypothesis.latestMaterialGeneration()) {
            audit.record(
                    input.reviewId(),
                    hypothesis.hypothesisId(),
                    prior.decisionId(),
                    ModelReviewApplicationAudit.Outcome.STALE,
                    clock.now());
            return false;
        }
        var outcome = outcome(input);
        ReasonCode blocked = null;
        if (outcome == DecisionOutcome.ACCEPT) {
            if (!ModelAcceptanceGate.grounded(prior.verificationReport())) {
                blocked = ReasonCode.LLM_ACCEPT_UNGROUNDED;
            } else if (prior.verificationReport().temporal().has(ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET)) {
                blocked = ReasonCode.LATE_SOURCE_FOR_AGGREGATE_TARGET;
            } else if (!ModelAcceptanceGate.directionEstablished(prior.verificationReport())) {
                blocked = ReasonCode.DIRECTION_UNCERTAIN;
            } else if (ModelAcceptanceGate.rejectStands(
                    store.latestModelReject(hypothesis.hypothesisId()), prior.verificationReport())) {
                blocked = ReasonCode.LLM_ACCEPT_AFTER_MODEL_REJECT;
            }
        }
        if (blocked != null) outcome = DecisionOutcome.DEFER;
        var existing = store.findDecision(
                prior.analysisId(), prior.verificationPolicyVersion(), prior.scoringPolicyVersion(), POLICY_VERSION);
        if (existing.isPresent()) {
            audit.record(
                    input.reviewId(),
                    hypothesis.hypothesisId(),
                    prior.decisionId(),
                    ModelReviewApplicationAudit.Outcome.STALE,
                    clock.now());
            return false;
        }
        var now = clock.now();
        var decision = new CausalDecision(
                UUID.randomUUID(),
                hypothesis.nextDecisionVersion(),
                hypothesis.hypothesisId(),
                prior.analysisId(),
                prior.candidateId(),
                prior.targetGeneration(),
                outcome,
                prior.recommendedRelationType(),
                outcome == DecisionOutcome.ACCEPT ? input.acceptedRelationType() : null,
                CausalDecision.Authority.LLM,
                prior.verificationReport(),
                prior.supportProfile(),
                blocked != null ? List.of(blocked) : List.of(reason(input.outcome())),
                prior.verificationPolicyVersion(),
                prior.scoringPolicyVersion(),
                POLICY_VERSION,
                fingerprint(input, prior),
                now,
                input.reviewId());
        var current = store.currentRelation(hypothesis.hypothesisId());
        var activation = CausalGraphActivationGuard.prepare(store, current, decision, hypothesis, publicationEnabled);
        decision = activation.decision();
        var transition = activation.transition();
        store.commitDecision(decision, transition, now);
        audit.record(
                input.reviewId(),
                hypothesis.hypothesisId(),
                prior.decisionId(),
                ModelReviewApplicationAudit.Outcome.APPLIED,
                now);
        var relation = !publicationEnabled
                ? null
                : transition.version() != null
                        ? transition.version()
                        : current.filter(it -> it.status() == RelationStatus.ACTIVE)
                                .orElse(null);
        publisher.decisionCompleted(decision, hypothesis, relation, input.correlationId());
        if (publicationEnabled && transition.change() != RelationLifecycle.Change.NONE) {
            publisher.relationChanged(transition.change(), transition.version(), input.correlationId());
        } else if (publicationEnabled && decision.outcome() == DecisionOutcome.REJECT && relation == null) {
            publisher.relationRejected(decision, hypothesis, input.correlationId());
        }
        return true;
    }

    /**
     * REL-70. The stored evidence level is the verdict's own level. Legacy gates stay on {@link #apply}.
     */
    public boolean applyFinal(FinalInput input) {
        return transactions.inTransaction(() -> applyFinalInTransaction(input));
    }

    /**
     * Applies a semantic verdict, or records a terminal technical application failure. A malformed ACCEPT can
     * therefore never create a relation and can no longer remain invisible as an endlessly runnable review.
     */
    public boolean applyFinalOrRecordContractFailure(FinalInput input) {
        try {
            return applyFinal(input);
        } catch (ValidationContractException invalid) {
            return recordContractFailure(input.reviewId(), input.priorDecisionId(), input.hypothesisId());
        }
    }

    public boolean recordContractFailure(UUID reviewId, UUID priorDecisionId, UUID hypothesisId) {
        return recordOperational(
                reviewId,
                priorDecisionId,
                hypothesisId,
                SemanticState.TECHNICAL_BLOCKED,
                SchedulingState.FAILED,
                "FINAL_VERDICT_CONTRACT_INVALID");
    }

    /** Records an operational terminal state without creating a causal decision or changing publication. */
    public boolean recordOperational(
            UUID reviewId, UUID priorDecisionId, UUID hypothesisId, OperationalOutcome outcome) {
        return recordOperational(
                reviewId,
                priorDecisionId,
                hypothesisId,
                outcome.semanticState,
                outcome.schedulingState,
                outcome.name());
    }

    private boolean recordOperational(
            UUID reviewId,
            UUID priorDecisionId,
            UUID hypothesisId,
            SemanticState semanticState,
            SchedulingState schedulingState,
            String reasonCode) {
        return transactions.inTransaction(() -> {
            var prior = store.findDecision(priorDecisionId)
                    .orElseThrow(() -> new ValidationContractException("model review refers to an unknown decision"));
            if (!prior.hypothesisId().equals(hypothesisId)) {
                throw new ValidationContractException("model review decision/hypothesis mismatch");
            }
            audit.recordOperational(
                    reviewId, hypothesisId, priorDecisionId, semanticState, schedulingState, reasonCode, clock.now());
            return true;
        });
    }

    private boolean applyFinalInTransaction(FinalInput input) {
        Objects.requireNonNull(input);
        var prior = store.findDecision(input.priorDecisionId())
                .orElseThrow(() -> new ValidationContractException("model review refers to an unknown decision"));
        if (!prior.hypothesisId().equals(input.hypothesisId())) {
            throw new ValidationContractException("model review decision/hypothesis mismatch");
        }
        var hypothesis = store.lockHypothesis(input.hypothesisId())
                .orElseThrow(() -> new ValidationContractException("model review refers to an unknown hypothesis"));
        if (!prior.decisionId().equals(hypothesis.latestDecisionId())) {
            audit.record(
                    input.reviewId(),
                    hypothesis.hypothesisId(),
                    prior.decisionId(),
                    ModelReviewApplicationAudit.Outcome.STALE,
                    clock.now());
            return false;
        }
        if (prior.targetGeneration() < hypothesis.latestMaterialGeneration()) {
            audit.record(
                    input.reviewId(),
                    hypothesis.hypothesisId(),
                    prior.decisionId(),
                    ModelReviewApplicationAudit.Outcome.STALE,
                    clock.now());
            return false;
        }
        var sourceId = input.sourceEventId();
        var targetId = input.targetEventId();
        if (!hypothesis.identity().sourceEventId().equals(sourceId)
                || !hypothesis.identity().targetEventId().equals(targetId)) {
            throw new ValidationContractException("final verdict pair/hypothesis mismatch");
        }
        var result = FinalVerdictActivation.decide(new FinalVerdictActivation.Verdict(
                input.contractVersion(),
                input.outcome().name(),
                input.direction(),
                input.evidenceLevel(),
                input.acceptedRelationType() == null
                        ? null
                        : input.acceptedRelationType().name(),
                sourceId,
                targetId,
                input.evidenceResolved(),
                input.pairBound(),
                input.currentSnapshot(),
                input.materialFingerprint(),
                input.citedEvidenceIds(),
                input.directionEvidenceIds(),
                input.supportingEvidenceIds(),
                input.counterEvidenceIds(),
                input.alternativeEvidenceIds(),
                input.mechanismEvidenceIds(),
                input.evidenceCatalog()));
        var existing = store.findDecision(
                prior.analysisId(),
                prior.verificationPolicyVersion(),
                prior.scoringPolicyVersion(),
                FinalVerdictActivation.VERSION);
        if (existing.isPresent()) {
            audit.record(
                    input.reviewId(),
                    hypothesis.hypothesisId(),
                    prior.decisionId(),
                    ModelReviewApplicationAudit.Outcome.STALE,
                    clock.now());
            return false;
        }
        var now = clock.now();
        var decision = new CausalDecision(
                UUID.randomUUID(),
                hypothesis.nextDecisionVersion(),
                hypothesis.hypothesisId(),
                prior.analysisId(),
                prior.candidateId(),
                prior.targetGeneration(),
                result.outcome(),
                prior.recommendedRelationType(),
                result.outcome() == DecisionOutcome.ACCEPT ? input.acceptedRelationType() : null,
                CausalDecision.Authority.LLM,
                prior.verificationReport(),
                prior.supportProfile(),
                result.reasons(),
                prior.verificationPolicyVersion(),
                prior.scoringPolicyVersion(),
                FinalVerdictActivation.VERSION,
                ValidationFingerprint.sha256(String.join(
                        "|",
                        FinalVerdictActivation.VERSION,
                        input.reviewId().toString(),
                        input.outcome().name(),
                        input.direction(),
                        input.evidenceLevel())),
                now,
                input.reviewId());
        var current = store.currentRelation(hypothesis.hypothesisId());
        var evidence = EvidenceLevel.valueOf(result.evidenceLevel());
        var publication = PublicationEligibility.decide(
                SemanticState.of(result.outcome()),
                SchedulingState.COMPLETED,
                evidence,
                true,
                publicationEnabled,
                true);
        var lifecycleEnabled = publicationEnabled
                && (decision.outcome() != DecisionOutcome.ACCEPT || publication == PublicationState.ACTIVE);
        var activation = CausalGraphActivationGuard.prepare(store, current, decision, hypothesis, lifecycleEnabled);
        decision = activation.decision();
        var transition = activation.transition();
        store.commitDecision(decision, transition, now, result.evidenceLevel());
        audit.record(
                input.reviewId(),
                hypothesis.hypothesisId(),
                prior.decisionId(),
                ModelReviewApplicationAudit.Outcome.APPLIED,
                now);
        var relation = !publicationEnabled
                ? null
                : transition.version() != null
                        ? transition.version()
                        : current.filter(it -> it.status() == RelationStatus.ACTIVE)
                                .orElse(null);
        publisher.decisionCompleted(decision, hypothesis, relation, input.correlationId());
        if (publicationEnabled && transition.change() != RelationLifecycle.Change.NONE) {
            publisher.relationChanged(transition.change(), transition.version(), input.correlationId());
        }
        return true;
    }

    public record FinalInput(
            UUID reviewId,
            UUID priorDecisionId,
            UUID hypothesisId,
            ModelOutcome outcome,
            RelationType acceptedRelationType,
            String direction,
            String evidenceLevel,
            int contractVersion,
            boolean evidenceResolved,
            boolean pairBound,
            UUID sourceEventId,
            UUID targetEventId,
            boolean currentSnapshot,
            String materialFingerprint,
            List<String> citedEvidenceIds,
            List<String> directionEvidenceIds,
            List<String> supportingEvidenceIds,
            List<String> counterEvidenceIds,
            List<String> alternativeEvidenceIds,
            List<String> mechanismEvidenceIds,
            List<FinalVerdictActivation.EvidenceProof> evidenceCatalog,
            UUID correlationId) {
        public FinalInput {
            citedEvidenceIds = List.copyOf(citedEvidenceIds == null ? List.of() : citedEvidenceIds);
            directionEvidenceIds = List.copyOf(directionEvidenceIds == null ? List.of() : directionEvidenceIds);
            supportingEvidenceIds =
                    List.copyOf(supportingEvidenceIds == null ? citedEvidenceIds : supportingEvidenceIds);
            counterEvidenceIds = List.copyOf(counterEvidenceIds == null ? List.of() : counterEvidenceIds);
            alternativeEvidenceIds = List.copyOf(alternativeEvidenceIds == null ? List.of() : alternativeEvidenceIds);
            mechanismEvidenceIds = List.copyOf(mechanismEvidenceIds == null ? List.of() : mechanismEvidenceIds);
            evidenceCatalog = List.copyOf(evidenceCatalog == null ? List.of() : evidenceCatalog);
        }
    }

    private static DecisionOutcome outcome(Input input) {
        return switch (input.outcome()) {
            case LLM_ACCEPT -> {
                if (input.acceptedRelationType() == null)
                    throw new ValidationContractException("LLM accept has no relation type");
                yield DecisionOutcome.ACCEPT;
            }
            case LLM_REJECT -> {
                if (input.acceptedRelationType() != null)
                    throw new ValidationContractException("LLM reject has relation type");
                yield DecisionOutcome.REJECT;
            }
            case LLM_UNRESOLVED -> {
                if (input.acceptedRelationType() != null)
                    throw new ValidationContractException("LLM unresolved has relation type");
                yield DecisionOutcome.DEFER;
            }
        };
    }

    private static ReasonCode reason(ModelOutcome outcome) {
        return switch (outcome) {
            case LLM_ACCEPT -> ReasonCode.LLM_ACCEPTED;
            case LLM_REJECT -> ReasonCode.LLM_REJECTED;
            case LLM_UNRESOLVED -> ReasonCode.LLM_UNRESOLVED;
        };
    }

    private static String fingerprint(Input input, CausalDecision prior) {
        return ValidationFingerprint.sha256(String.join(
                "|",
                POLICY_VERSION,
                input.reviewId().toString(),
                prior.decisionId().toString(),
                input.outcome().name(),
                String.valueOf(input.acceptedRelationType()),
                Double.toString(input.confidence())));
    }
}
