package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.causality.analysisresults.CausalPublicationPolicy;
import dev.vlfors.chainnews.causality.analysisresults.OpenCausalDecisionReader;
import dev.vlfors.chainnews.causality.analysisresults.PropositionAwareDossier;
import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import dev.vlfors.chainnews.validation.internal.application.port.CausalDecisionStore;
import dev.vlfors.chainnews.validation.internal.application.port.RelationDecisionPublisher;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationClock;
import dev.vlfors.chainnews.validation.internal.application.port.ValidationTransactions;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions;
import dev.vlfors.chainnews.validation.internal.domain.EventRelation;
import dev.vlfors.chainnews.validation.internal.domain.HypothesisIdentity;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationEvidenceRef;
import dev.vlfors.chainnews.validation.internal.domain.RelationLifecycle;
import dev.vlfors.chainnews.validation.internal.domain.RelationStatus;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ResolutionStatus;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Converts a current publishable open-endpoint decision into validation's canonical relation lifecycle. */
public final class PublishOpenCausalDecision {
    private static final String MESSAGE_TYPE = "CAUSAL_OPEN_DECISION_COMPLETED_V1";
    private static final String VERIFICATION_VERSION = "open-final-adjudication-verification-v1";
    private static final String SCORING_VERSION = "open-final-adjudication-score-v1";
    static final String DECISION_VERSION = "open-proposition-publication-v1";

    private final OpenCausalDecisionReader reader;
    private final CausalDecisionStore store;
    private final RelationDecisionPublisher publisher;
    private final ValidationTransactions transactions;
    private final ValidationClock clock;
    private final boolean publicationEnabled;

    public PublishOpenCausalDecision(
            OpenCausalDecisionReader reader,
            CausalDecisionStore store,
            RelationDecisionPublisher publisher,
            ValidationTransactions transactions,
            ValidationClock clock,
            boolean publicationEnabled) {
        this.reader = reader;
        this.store = store;
        this.publisher = publisher;
        this.transactions = transactions;
        this.clock = clock;
        this.publicationEnabled = publicationEnabled;
    }

    public boolean apply(UUID messageId, UUID analysisId, UUID correlationId) {
        return transactions.inTransaction(() -> applyInTransaction(messageId, analysisId, correlationId));
    }

    private boolean applyInTransaction(UUID messageId, UUID analysisId, UUID correlationId) {
        var now = clock.now();
        if (!store.acceptMessage(messageId, MESSAGE_TYPE, now)) return false;
        var input = reader.find(analysisId)
                .orElseThrow(() -> new ValidationContractException("open decision detail is not visible"));
        if (!input.analysisId().equals(analysisId)) throw new ValidationContractException("open decision id mismatch");
        if (!input.openHypothesisId().equals(input.dossier().hypothesis().hypothesisId())) {
            throw new ValidationContractException("open decision hypothesis mismatch");
        }
        var advance = store.advanceOpenHypothesis(
                input.openHypothesisId(),
                input.dossier().hypothesis().hypothesisVersion(),
                analysisId,
                CausalDecisionStore.OpenHypothesisState.DECISION,
                now);
        if (!advance.accepted()) {
            store.recordInboxOutcome(messageId, "STALE_OPEN_VERSION");
            return false;
        }
        var conclusion = switch (input.outcome()) {
            case "LLM_ACCEPT" -> CausalPublicationPolicy.Conclusion.SUPPORTED;
            case "LLM_REJECT" -> CausalPublicationPolicy.Conclusion.NOT_SUPPORTED;
            default -> CausalPublicationPolicy.Conclusion.UNDETERMINED;
        };
        var policy = CausalPublicationPolicy.decide(
                input.dossier().hypothesis(),
                conclusion,
                input.current()
                        ? CausalPublicationPolicy.InputState.CURRENT_VALID
                        : CausalPublicationPolicy.InputState.STALE);
        if (!input.publishable() || !policy.publishable()) {
            store.recordInboxOutcome(messageId, "NOT_PUBLISHABLE");
            return false;
        }
        if (!"LLM_ACCEPT".equals(input.outcome()) || !policy.relationType().equals(input.relationType())) {
            throw new ValidationContractException("publishable open decision is inconsistent");
        }
        var source = input.dossier().hypothesis().source().eventId();
        var target = input.dossier().hypothesis().target().eventId();
        if (source == null || target == null || source.equals(target)) {
            throw new ValidationContractException("publishable open decision needs two canonical events");
        }
        var proofs = proofs(input.dossier(), source, target);
        var adjudication = input.adjudication();
        var cited = union(
                adjudication.supportingEvidenceIds(),
                adjudication.counterEvidenceIds(),
                adjudication.alternativeEvidenceIds());
        var activation = FinalVerdictActivation.decide(new FinalVerdictActivation.Verdict(
                adjudication.contractVersion(),
                input.outcome(),
                adjudication.direction(),
                adjudication.evidenceLevel(),
                input.relationType(),
                source,
                target,
                true,
                true,
                input.current(),
                input.dossier().materialFingerprint(),
                cited,
                adjudication.directionEvidenceIds(),
                adjudication.supportingEvidenceIds(),
                adjudication.counterEvidenceIds(),
                adjudication.alternativeEvidenceIds(),
                proofs));
        if (activation.outcome() != DecisionOutcome.ACCEPT) {
            store.recordInboxOutcome(messageId, "FINAL_VERDICT_NOT_ACCEPTED");
            return false;
        }
        var identity = HypothesisIdentity.influence(source, target);
        var registration = store.ensureHypothesis(identity, now);
        var hypothesis = store.lockHypothesis(registration.hypothesisId()).orElseThrow();
        if (store.analysisDecided(hypothesis.hypothesisId(), analysisId)) {
            store.recordInboxOutcome(messageId, "ALREADY_DECIDED");
            return false;
        }
        var type = RelationType.valueOf(input.relationType());
        var report = report(hypothesis.hypothesisId(), input, type, proofs, activation);
        var score = "SUPPORTED".equals(adjudication.evidenceLevel()) ? 1.0 : 0.75;
        var profile = new DecisionSupportProfile(
                temporalComponent(adjudication.temporalAssessment()),
                score,
                score,
                0.5,
                1.0,
                adjudication.counterEvidenceIds().isEmpty() ? 0 : 0.5,
                adjudication.alternativeEvidenceIds().isEmpty() ? 0 : 0.5,
                score,
                SCORING_VERSION);
        var authority = "LUNA".equals(input.authoritativeTier())
                ? CausalDecision.Authority.POLICY
                : CausalDecision.Authority.LLM;
        var decision = new CausalDecision(
                UUID.randomUUID(),
                hypothesis.nextDecisionVersion(),
                hypothesis.hypothesisId(),
                analysisId,
                null,
                input.dossier().hypothesis().hypothesisVersion(),
                activation.outcome(),
                type,
                type,
                authority,
                report,
                profile,
                activation.reasons(),
                VERIFICATION_VERSION,
                SCORING_VERSION,
                DECISION_VERSION,
                input.dossier().materialFingerprint(),
                now,
                adjudication.reviewId());
        var current = store.currentRelation(hypothesis.hypothesisId());
        var mayReplaceCurrent = publicationEnabled
                && current.map(relation -> canReplace(input, relation)).orElse(true);
        var graphActivation = CausalGraphActivationGuard.prepareOpenAcceptance(
                store, current, decision, hypothesis, publicationEnabled, mayReplaceCurrent);
        decision = graphActivation.decision();
        var transition = graphActivation.transition();
        if (publicationEnabled
                && !graphActivation.cycleBlocked()
                && transition.change() == RelationLifecycle.Change.NONE) {
            store.recordInboxOutcome(messageId, "RELATION_NOT_ACTIVATED");
            return false;
        }
        store.commitDecision(decision, transition, now, activation.evidenceLevel());
        var relation = transition.version() != null ? transition.version() : current.orElse(null);
        publisher.decisionCompleted(decision, hypothesis, relation, correlationId);
        if (publicationEnabled && transition.change() != RelationLifecycle.Change.NONE) {
            publisher.relationChanged(transition.change(), transition.version(), correlationId);
        }
        store.recordInboxOutcome(
                messageId,
                graphActivation.cycleBlocked() ? "GRAPH_CYCLE_DEFERRED" : publicationEnabled ? "PUBLISHED" : "SHADOW");
        return publicationEnabled && !graphActivation.cycleBlocked();
    }

    private boolean canReplace(OpenCausalDecisionReader.Decision input, EventRelation relation) {
        if (relation.status() == RelationStatus.REVOKED
                && !store.revokedForMaterialChange(relation.relationId(), relation.relationVersion())) {
            return false;
        }
        if (DECISION_VERSION.equals(relation.decisionPolicyVersion())) {
            var previous = reader.find(relation.analysisId())
                    .filter(decision -> decision.openHypothesisId().equals(input.openHypothesisId()));
            if (previous.isPresent()) {
                return input.dossier().hypothesis().hypothesisVersion()
                        > previous.orElseThrow().dossier().hypothesis().hypothesisVersion();
            }
        }
        // Different workflows and different open hypotheses have independent version counters.
        // Use the saved verdict time so delayed delivery cannot revive or overwrite a newer relation.
        return input.decidedAt().isAfter(relation.validFrom());
    }

    private static VerificationReport report(
            UUID hypothesisId,
            OpenCausalDecisionReader.Decision input,
            RelationType type,
            List<FinalVerdictActivation.EvidenceProof> proofs,
            FinalVerdictActivation.Result activation) {
        var temporal = "COMPATIBLE".equals(input.adjudication().temporalAssessment())
                ? TemporalOutcome.TEMPORAL_CONFIRMED
                : TemporalOutcome.TEMPORAL_INDETERMINATE;
        var pass = new CheckResult(CheckResult.Verdict.PASS, List.of());
        var refs = proofs.stream()
                .filter(proof -> activationIds(input).contains(proof.evidenceId()))
                .map(proof -> evidenceRef(hypothesisId, input.analysisId(), proof, input))
                .toList();
        var facts = new VerificationReport.Facts(
                true, false, "SUPPORTED", type, List.of(), List.of(), List.of(), "PASSED", List.of(), List.of(), true);
        return new VerificationReport(
                hypothesisId,
                input.analysisId(),
                VERIFICATION_VERSION,
                temporal,
                new CheckResult(CheckResult.Verdict.PASS, List.of(temporal.code())),
                pass,
                pass,
                pass,
                pass,
                refs,
                facts);
    }

    private static RelationEvidenceRef evidenceRef(
            UUID hypothesisId,
            UUID analysisId,
            FinalVerdictActivation.EvidenceProof proof,
            OpenCausalDecisionReader.Decision input) {
        var relation = proof.claimId() != null;
        var counter = input.adjudication().counterEvidenceIds().contains(proof.evidenceId());
        return new RelationEvidenceRef(
                hypothesisId,
                analysisId,
                proof.evidenceId(),
                proof.eventId(),
                proof.articleId(),
                proof.mentionId(),
                "open-dossier",
                proof.contentHash(),
                relation ? EvidenceDimensions.Role.EXPLICIT_CAUSAL_CLAIM : EvidenceDimensions.Role.CONTEXT_ONLY,
                counter ? EvidenceDimensions.Position.CONTRADICTS : EvidenceDimensions.Position.SUPPORTS,
                relation ? EvidenceDimensions.TargetKind.RELATION : EvidenceDimensions.TargetKind.EVENT,
                relation ? EvidenceDimensions.RELATION_REF : proof.eventId().toString(),
                EvidenceDimensions.AssertionMode.EXPLICIT,
                EvidenceDimensions.Strength.MODERATE,
                ResolutionStatus.RESOLVED_EXACT);
    }

    private static List<FinalVerdictActivation.EvidenceProof> proofs(
            PropositionAwareDossier dossier, UUID sourceEventId, UUID targetEventId) {
        var result = new ArrayList<FinalVerdictActivation.EvidenceProof>();
        for (var item : dossier.evidenceCatalog()) {
            var relation = item.causeEndpointId() != null;
            var eventId = relation ? sourceEventId : endpointEvent(dossier, item.endpointId());
            var mentionId = item.endpointId() == null ? uuid("mention|" + item.evidenceId()) : item.endpointId();
            var articleId = item.articleId() == null ? uuid("article|" + item.evidenceId()) : item.articleId();
            result.add(new FinalVerdictActivation.EvidenceProof(
                    item.evidenceId(),
                    eventId,
                    mentionId,
                    articleId,
                    item.evidenceId(),
                    0,
                    Math.max(1, item.statement().length()),
                    ValidationFingerprint.sha256(item.statement()),
                    relation ? uuid("claim|" + item.evidenceId()) : null,
                    relation ? sourceEventId : null,
                    relation ? targetEventId : null,
                    relation ? "BOUND" : null,
                    true));
        }
        return result;
    }

    private static UUID endpointEvent(PropositionAwareDossier dossier, UUID endpointId) {
        if (dossier.hypothesis().source().endpointId().equals(endpointId))
            return dossier.hypothesis().source().eventId();
        if (dossier.hypothesis().target().endpointId().equals(endpointId))
            return dossier.hypothesis().target().eventId();
        throw new ValidationContractException("dossier evidence has a foreign endpoint");
    }

    @SafeVarargs
    private static List<String> union(List<String>... values) {
        var result = new LinkedHashSet<String>();
        for (var items : values) result.addAll(items);
        return List.copyOf(result);
    }

    private static Set<String> activationIds(OpenCausalDecisionReader.Decision input) {
        return Set.copyOf(union(
                input.adjudication().supportingEvidenceIds(),
                input.adjudication().counterEvidenceIds(),
                input.adjudication().alternativeEvidenceIds()));
    }

    private static double temporalComponent(String value) {
        return "COMPATIBLE".equals(value) ? 1.0 : 0.5;
    }

    private static UUID uuid(String value) {
        return ValidationFingerprint.uuidV5(new UUID(0, 126), value);
    }
}
