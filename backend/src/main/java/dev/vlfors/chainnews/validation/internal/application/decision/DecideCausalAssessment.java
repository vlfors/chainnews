package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.ValidationRetryableException;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentNotification;
import dev.vlfors.chainnews.validation.internal.application.port.CausalAnalysisResultLookup;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTelemetry;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.application.scoring.SupportScorer;
import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.CandidateDiscovery;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.RelationHypothesis;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Owns the decision transaction: inbox, hypothesis lock, verification report, immutable decision,
 * relation lifecycle and outbox commit together. The notification is only a trigger; every input
 * comes from the exact immutable detail. Semantic insufficiency is a DEFER, never a retry.
 */
public final class DecideCausalAssessment {
    public enum Outcome {
        DECIDED,
        DUPLICATE_MESSAGE,
        EXISTING_DECISION,
        STALE_GENERATION,
        IGNORED_UNSUPPORTED,
        /** REL-59: a final decision stands because nothing about the pair justifies revising it. */
        KEPT_FINAL_DECISION
    }

    public static final String MESSAGE_TYPE = "CAUSAL_ASSESSMENT_COMPLETED_V2";

    private final CausalDecisionStore store;
    private final CausalAnalysisResultLookup reader;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;
    private final ValidationTelemetry telemetry;
    private final AssessmentVerifier verifier = new AssessmentVerifier();
    private final SupportScorer scorer = new SupportScorer();
    private final CausalDecisionPolicy policy = new CausalDecisionPolicy();
    private final boolean revisionV2;

    /** @deprecated Uses the lexical revision policy. The application default passes revision v2. */
    @Deprecated
    public DecideCausalAssessment(
            CausalDecisionStore store,
            CausalAnalysisResultLookup reader,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry) {
        this(store, reader, publisher, transactions, clock, telemetry, false);
    }

    public DecideCausalAssessment(
            CausalDecisionStore store,
            CausalAnalysisResultLookup reader,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            ValidationTelemetry telemetry,
            boolean revisionV2) {
        this.store = Objects.requireNonNull(store);
        this.reader = Objects.requireNonNull(reader);
        this.publisher = Objects.requireNonNull(publisher);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.telemetry = Objects.requireNonNull(telemetry);
        this.revisionV2 = revisionV2;
    }

    public Outcome handle(AssessmentNotification notification) {
        var started = clock.now();
        var outcome = transactions.inTransaction(() -> decide(notification));
        telemetry.inbox("ASSESSMENT_" + outcome);
        telemetry.latency(Math.max(0, clock.now().toEpochMilli() - started.toEpochMilli()));
        return outcome;
    }

    private Outcome decide(AssessmentNotification notification) {
        var now = clock.now();
        if (!store.acceptMessage(notification.messageId(), MESSAGE_TYPE, now)) return Outcome.DUPLICATE_MESSAGE;
        if (notification.hypothesisId() == null) {
            // v1 or another pre-registration contract: it can never create or change a relation.
            store.recordInboxOutcome(notification.messageId(), Outcome.IGNORED_UNSUPPORTED.name());
            return Outcome.IGNORED_UNSUPPORTED;
        }
        var detail = reader.find(notification.analysisId())
                .orElseThrow(() -> new ValidationRetryableException("analysis detail is not visible yet"));
        requireSameHeader(notification, detail);
        var hypothesis = store.lockHypothesis(notification.hypothesisId())
                .orElseThrow(() -> new ValidationContractException("assessment for an unregistered hypothesis"));
        if (!hypothesis.identity().sourceEventId().equals(detail.sourceEventId())
                || !hypothesis.identity().targetEventId().equals(detail.targetEventId())) {
            throw new ValidationContractException("assessment pair does not match the hypothesis identity");
        }
        var existing = store.findDecision(
                detail.analysisId(), AssessmentVerifier.VERSION, SupportScorer.VERSION, CausalDecisionPolicy.VERSION);
        if (existing.isPresent()) {
            store.recordInboxOutcome(notification.messageId(), Outcome.EXISTING_DECISION.name());
            return Outcome.EXISTING_DECISION;
        }
        var reevaluation = store.analysisDecided(hypothesis.hypothesisId(), detail.analysisId());
        if (detail.targetGeneration() < hypothesis.latestTargetGeneration() && !reevaluation) {
            telemetry.staleGeneration();
            store.recordInboxOutcome(notification.messageId(), Outcome.STALE_GENERATION.name());
            return Outcome.STALE_GENERATION;
        }
        if (detail.targetGeneration() == hypothesis.latestTargetGeneration() && hypothesis.latestDecisionId() != null) {
            var latest = store.findDecision(hypothesis.latestDecisionId()).orElseThrow();
            if (!Objects.equals(latest.candidateId(), detail.candidateId())) {
                throw new ValidationContractException("same target generation with another pair identity");
            }
        }
        if (!store.attachAnalysis(hypothesis.hypothesisId(), discovery(detail), detail.analysisId())) {
            throw new ValidationContractException("assessment does not match its pre-registered discovery");
        }
        if (keepsFinalDecision(hypothesis, detail, now)) {
            telemetry.revision("KEPT");
            store.recordInboxOutcome(notification.messageId(), Outcome.KEPT_FINAL_DECISION.name());
            return Outcome.KEPT_FINAL_DECISION;
        }

        var report = verifier.verify(hypothesis, detail);
        var profile = scorer.score(report);
        var verdict = policy.decide(report, detail.sourceEventId(), detail.targetEventId());
        var decision = new CausalDecision(
                UUID.randomUUID(),
                hypothesis.nextDecisionVersion(),
                hypothesis.hypothesisId(),
                detail.analysisId(),
                detail.candidateId(),
                detail.targetGeneration(),
                verdict.outcome(),
                recommended(detail),
                verdict.acceptedRelationType(),
                CausalDecision.Authority.POLICY,
                report,
                profile,
                verdict.reasonCodes(),
                AssessmentVerifier.VERSION,
                SupportScorer.VERSION,
                CausalDecisionPolicy.VERSION,
                inputFingerprint(hypothesis.hypothesisId(), detail),
                now);
        var current = store.currentRelation(hypothesis.hypothesisId());
        var activation = CausalGraphActivationGuard.prepare(store, current, decision, hypothesis, true);
        decision = activation.decision();
        var transition = activation.transition();
        store.commitDecision(decision, transition, now);

        var correlationId = notification.correlationId();
        var relation = transition.version() != null
                ? transition.version()
                : current.filter(it -> it.status() == RelationStatus.ACTIVE).orElse(null);
        publisher.decisionCompleted(decision, hypothesis, relation, correlationId);
        if (decision.outcome() == DecisionOutcome.DEFER
                && !activation.cycleBlocked()
                && !"DETERMINISTIC".equals(detail.qualityStatus())) {
            publisher.modelReviewRequested(decision, hypothesis, correlationId);
        }
        if (transition.change() != RelationLifecycle.Change.NONE) {
            publisher.relationChanged(transition.change(), transition.version(), correlationId);
            telemetry.relation(transition.change().name());
        } else if (decision.outcome() == DecisionOutcome.REJECT && relation == null) {
            publisher.relationRejected(decision, hypothesis, correlationId);
            telemetry.relation("REJECTED");
        }
        store.recordInboxOutcome(notification.messageId(), Outcome.DECIDED.name());
        record(decision);
        return Outcome.DECIDED;
    }

    /**
     * REL-59: the latest decision is final and this analysis brings no revision reason for the pair, so the
     * decision stands and no model review is requested. Revisions and kept decisions are both recorded.
     */
    private boolean keepsFinalDecision(RelationHypothesis hypothesis, AssessmentDetail detail, Instant now) {
        if (hypothesis.latestDecisionId() == null) return false;
        var latest = store.findDecision(hypothesis.latestDecisionId()).orElse(null);
        if (latest == null
                || !DecisionRevisionPolicy.finalDecision(latest)
                || latest.analysisId().equals(detail.analysisId())) {
            return false;
        }
        var before = reader.find(latest.analysisId()).orElse(null);
        if (before == null) return false;
        var reasons = revisionV2
                ? MaterialRevision.reasons(
                        MaterialRevision.snapshot(
                                before,
                                rules(
                                        before,
                                        latest.verificationPolicyVersion(),
                                        latest.scoringPolicyVersion(),
                                        latest.decisionPolicyVersion())),
                        MaterialRevision.snapshot(
                                detail,
                                rules(
                                        detail,
                                        AssessmentVerifier.VERSION,
                                        SupportScorer.VERSION,
                                        CausalDecisionPolicy.VERSION)))
                : DecisionRevisionPolicy.reasons(latest, before, detail);
        store.recordRevision(
                hypothesis.hypothesisId(), latest.decisionId(), detail.analysisId(), !reasons.isEmpty(), reasons, now);
        if (!reasons.isEmpty()) telemetry.revision("REVISED");
        return reasons.isEmpty();
    }

    private static String rules(AssessmentDetail detail, String verification, String scoring, String decision) {
        return detail.contractVersion() + "|" + verification + "|" + scoring + "|" + decision;
    }

    private void record(CausalDecision decision) {
        decision.reasonCodes()
                .forEach(code ->
                        telemetry.decision(decision.outcome().name(), code.name(), decision.decisionPolicyVersion()));
        var report = decision.verificationReport();
        verdict(report.temporal(), "temporal");
        verdict(report.evidence(), "evidence");
        verdict(report.mechanism(), "mechanism");
        verdict(report.alternatives(), "alternatives");
        verdict(report.consistency(), "consistency");
        report.evidenceRefs()
                .forEach(ref -> telemetry.evidence(ref.resolutionStatus().name()));
        telemetry.supportScore(decision.supportProfile().supportScore());
    }

    private void verdict(CheckResult check, String section) {
        if (check.verdict() == CheckResult.Verdict.PASS) return;
        check.reasonCodes()
                .forEach(code -> telemetry.verification(section, check.verdict().name(), code.name()));
    }

    /** The notification header must equal the immutable detail; a conflict is permanent. */
    private static void requireSameHeader(AssessmentNotification header, AssessmentDetail detail) {
        var same = header.analysisId().equals(detail.analysisId())
                && Objects.equals(header.candidateId(), detail.candidateId())
                && header.candidateLifecycleVersion() == detail.candidateLifecycleVersion()
                && Objects.equals(header.evaluationFingerprint(), detail.evaluationFingerprint())
                && Objects.equals(header.runId(), detail.runId())
                && header.targetGeneration() == detail.targetGeneration()
                && Objects.equals(header.sourceEventId(), detail.sourceEventId())
                && Objects.equals(header.targetEventId(), detail.targetEventId())
                && Objects.equals(header.inputFingerprint(), detail.inputFingerprint())
                && (detail.contractVersion() != 2
                        || (Objects.equals(header.hypothesisId(), detail.hypothesisId())
                                && Objects.equals(header.contextFingerprint(), detail.contextFingerprint())));
        if (!same) throw new ValidationContractException("notification header differs from the analysis detail");
    }

    private static CandidateDiscovery discovery(AssessmentDetail detail) {
        try {
            return new CandidateDiscovery(
                    detail.candidateId(),
                    detail.candidateLifecycleVersion(),
                    detail.evaluationFingerprint(),
                    detail.runId(),
                    detail.targetGeneration());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new ValidationContractException("invalid candidate identity in the analysis detail");
        }
    }

    private static RelationType recommended(AssessmentDetail detail) {
        if (detail.contractVersion() != 2 || detail.recommendedRelationType() == null) return null;
        for (var type : RelationType.values()) {
            if (type.name().equals(detail.recommendedRelationType())) return type;
        }
        return null;
    }

    /** Fingerprint of the exact input of the decision together with every policy version. */
    static String inputFingerprint(UUID hypothesisId, AssessmentDetail detail) {
        return ValidationFingerprint.sha256(String.join(
                "|",
                "causal-decision-input-v1",
                hypothesisId.toString(),
                detail.analysisId().toString(),
                Integer.toString(detail.contractVersion()),
                String.valueOf(detail.inputFingerprint()),
                String.valueOf(detail.contextFingerprint()),
                AssessmentVerifier.VERSION,
                SupportScorer.VERSION,
                CausalDecisionPolicy.VERSION));
    }
}
