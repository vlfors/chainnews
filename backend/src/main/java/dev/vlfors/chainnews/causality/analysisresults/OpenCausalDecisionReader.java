package dev.vlfors.chainnews.causality.analysisresults;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Authoritative PostgreSQL detail behind a causal-open-decision notification. */
public interface OpenCausalDecisionReader {
    Optional<Decision> find(UUID analysisId);

    record Decision(
            UUID analysisId,
            UUID openHypothesisId,
            String authoritativeTier,
            String outcome,
            String relationType,
            boolean publishable,
            String publicationReason,
            boolean current,
            PropositionAwareDossier dossier,
            Adjudication adjudication,
            Instant decidedAt) {}

    record Adjudication(
            UUID reviewId,
            int contractVersion,
            String evidenceLevel,
            String direction,
            List<String> directionEvidenceIds,
            List<String> supportingEvidenceIds,
            List<String> counterEvidenceIds,
            List<String> alternativeEvidenceIds,
            String temporalAssessment) {
        public Adjudication {
            directionEvidenceIds = List.copyOf(directionEvidenceIds);
            supportingEvidenceIds = List.copyOf(supportingEvidenceIds);
            counterEvidenceIds = List.copyOf(counterEvidenceIds);
            alternativeEvidenceIds = List.copyOf(alternativeEvidenceIds);
        }
    }
}
