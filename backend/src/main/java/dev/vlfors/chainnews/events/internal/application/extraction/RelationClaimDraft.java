package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;

/**
 * Untrusted relation claim exactly as the extractor returned it. Mention keys are already resolved to
 * draft indexes ({@code null} when a key is missing or does not identify exactly one mention).
 * {@link RelationClaimValidator} decides whether the claim crosses the trust boundary.
 */
public record RelationClaimDraft(
        String causeKey,
        String effectKey,
        Integer causeDraftIndex,
        Integer effectDraftIndex,
        String kind,
        String cue,
        String attribution,
        String attributedTo,
        Boolean hedged,
        Boolean negated,
        String mechanism,
        List<RelationClaimEvidenceDraft> evidence,
        Boolean authorPresentsAsExplanation,
        String polarity) {

    public RelationClaimDraft(
            String causeKey,
            String effectKey,
            Integer causeDraftIndex,
            Integer effectDraftIndex,
            String kind,
            String cue,
            String attribution,
            String attributedTo,
            Boolean hedged,
            Boolean negated,
            String mechanism,
            List<RelationClaimEvidenceDraft> evidence) {
        this(
                causeKey,
                effectKey,
                causeDraftIndex,
                effectDraftIndex,
                kind,
                cue,
                attribution,
                attributedTo,
                hedged,
                negated,
                mechanism,
                evidence,
                null,
                null);
    }

    public RelationClaimDraft {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public record RelationClaimEvidenceDraft(String segmentId, String quote) {}
}
