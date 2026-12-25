package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import java.util.List;
import java.util.UUID;

/** Minimal terminal Terra/Sol review envelope; detailed audit stays in causality PostgreSQL tables. */
record ModelReviewCompletedMessage(
        UUID messageId,
        Integer schemaVersion,
        UUID reviewId,
        UUID priorDecisionId,
        UUID hypothesisId,
        UUID sourceEventId,
        UUID targetEventId,
        String tier,
        String outcome,
        String relationType,
        Double confidence,
        String direction,
        String evidenceLevel,
        Integer contractVersion,
        Boolean evidenceResolved,
        Boolean pairBound,
        Boolean currentSnapshot,
        String materialFingerprint,
        List<String> citedEvidenceIds,
        List<String> directionEvidenceIds,
        List<String> supportingEvidenceIds,
        List<String> counterEvidenceIds,
        List<String> alternativeEvidenceIds,
        List<String> mechanismEvidenceIds,
        List<EvidenceProofMessage> evidenceCatalog) {
    record EvidenceProofMessage(
            String evidenceId,
            UUID eventId,
            UUID mentionId,
            UUID articleId,
            String contentHash,
            Integer startOffset,
            Integer endOffset,
            String quoteHash,
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            String bindingState,
            Boolean canonical) {}
}
