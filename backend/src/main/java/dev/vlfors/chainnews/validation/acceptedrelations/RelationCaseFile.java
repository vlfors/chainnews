package dev.vlfors.chainnews.validation.acceptedrelations;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Review view of one relation: Events, hypothesis, recommended type, temporal verification,
 * mechanism, supporting and counter evidence with article/mention refs, alternatives, uncertainties
 * and the decision. It is a review DTO, not a projection; it never changes a decision.
 */
public record RelationCaseFile(
        EventRelationView relation,
        Hypothesis hypothesis,
        Event sourceEvent,
        Event targetEvent,
        String recommendedRelationType,
        String assessmentConclusion,
        Temporal temporal,
        List<MechanismStep> mechanism,
        List<Evidence> supportingEvidence,
        List<Evidence> counterEvidence,
        List<Evidence> otherEvidence,
        List<Alternative> alternatives,
        List<String> uncertaintyCodes,
        List<String> uncertainties,
        Decision decision) {
    public RelationCaseFile {
        mechanism = List.copyOf(mechanism);
        supportingEvidence = List.copyOf(supportingEvidence);
        counterEvidence = List.copyOf(counterEvidence);
        otherEvidence = List.copyOf(otherEvidence);
        alternatives = List.copyOf(alternatives);
        uncertaintyCodes = List.copyOf(uncertaintyCodes);
        uncertainties = List.copyOf(uncertainties);
    }

    public record Hypothesis(
            UUID hypothesisId,
            UUID sourceEventId,
            UUID targetEventId,
            String relationFamily,
            String status,
            long revision) {}

    public record Event(
            UUID eventId,
            long factsVersion,
            String eventType,
            Instant start,
            Instant endExclusive,
            String granularity,
            String lifecycle) {}

    public record Temporal(
            String outcome,
            String stage2Relation,
            String stage2Plausibility,
            String stage2PolicyVersion,
            String verificationPolicyVersion) {}

    public record MechanismStep(
            int sequence, String causeRef, String effectRef, String change, String support, List<String> evidenceIds) {
        public MechanismStep {
            evidenceIds = List.copyOf(evidenceIds);
        }
    }

    /** Typed evidence reference with its resolution, article and mention; statement is bounded text. */
    public record Evidence(
            String evidenceId,
            UUID eventId,
            UUID articleId,
            UUID mentionId,
            String publisherKey,
            String evidenceRole,
            String position,
            String targetKind,
            String targetRef,
            String assertionMode,
            String strength,
            String resolutionStatus,
            String statement) {}

    public record Alternative(String description, String relativePlausibility) {}

    public record Decision(
            UUID decisionId,
            long decisionVersion,
            String outcome,
            String authority,
            List<String> reasonCodes,
            double supportScore,
            String scoreKind,
            String verificationPolicyVersion,
            String scoringPolicyVersion,
            String decisionPolicyVersion,
            Instant decidedAt) {
        public Decision {
            reasonCodes = List.copyOf(reasonCodes);
        }
    }
}
