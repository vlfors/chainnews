package dev.vlfors.chainnews.events.causalcontext;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One article's claim that {@code causeEventId} caused {@code effectEventId}. Only the verbatim
 * quote (at most 400 characters) leaves the module, never the article text. {@code kind} and
 * {@code attribution} are carried by name: EXPLICIT/IMPLIED and AUTHOR/ATTRIBUTED.
 */
public record RelationClaimEvidence(
        UUID claimId,
        UUID causeEventId,
        UUID effectEventId,
        UUID causeMentionId,
        UUID effectMentionId,
        UUID articleId,
        String publisherKey,
        Instant publishedAt,
        String language,
        String kind,
        String cue,
        String attribution,
        String attributedTo,
        boolean hedged,
        String mechanism,
        String quote,
        String provenanceFingerprint,
        int contractVersion,
        Boolean authorPresentsAsExplanation,
        String polarity,
        String bindingState,
        boolean canonical,
        String contentHash,
        Integer startOffset,
        Integer endOffset,
        String quoteHash) {
    public RelationClaimEvidence(
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            UUID causeMentionId,
            UUID effectMentionId,
            UUID articleId,
            String publisherKey,
            Instant publishedAt,
            String language,
            String kind,
            String cue,
            String attribution,
            String attributedTo,
            boolean hedged,
            String mechanism,
            String quote,
            String provenanceFingerprint) {
        this(
                claimId,
                causeEventId,
                effectEventId,
                causeMentionId,
                effectMentionId,
                articleId,
                publisherKey,
                publishedAt,
                language,
                kind,
                cue,
                attribution,
                attributedTo,
                hedged,
                mechanism,
                quote,
                provenanceFingerprint,
                1,
                null,
                null);
    }

    public RelationClaimEvidence(
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            UUID causeMentionId,
            UUID effectMentionId,
            UUID articleId,
            String publisherKey,
            Instant publishedAt,
            String language,
            String kind,
            String cue,
            String attribution,
            String attributedTo,
            boolean hedged,
            String mechanism,
            String quote,
            String provenanceFingerprint,
            int contractVersion,
            Boolean authorPresentsAsExplanation,
            String polarity) {
        this(
                claimId,
                causeEventId,
                effectEventId,
                causeMentionId,
                effectMentionId,
                articleId,
                publisherKey,
                publishedAt,
                language,
                kind,
                cue,
                attribution,
                attributedTo,
                hedged,
                mechanism,
                quote,
                provenanceFingerprint,
                contractVersion,
                authorPresentsAsExplanation,
                polarity,
                contractVersion == 2 ? "BOUND" : "LEGACY_BOUND",
                true,
                null,
                null,
                null,
                null);
    }

    public static final int MAX_QUOTE_LENGTH = 400;

    public RelationClaimEvidence {
        Objects.requireNonNull(claimId, "claimId must not be null");
        Objects.requireNonNull(causeEventId, "causeEventId must not be null");
        Objects.requireNonNull(effectEventId, "effectEventId must not be null");
        Objects.requireNonNull(causeMentionId, "causeMentionId must not be null");
        Objects.requireNonNull(effectMentionId, "effectMentionId must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(language, "language must not be null");
        Objects.requireNonNull(publisherKey, "publisherKey must not be null");
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        if (contractVersion == 1) {
            Objects.requireNonNull(kind, "kind must not be null");
            Objects.requireNonNull(cue, "cue must not be null");
        } else if (contractVersion != 2) {
            throw new IllegalArgumentException("unsupported proposition contract");
        }
        if (kind == null) kind = "PROPOSITION";
        if (cue == null) cue = "";
        Objects.requireNonNull(attribution, "attribution must not be null");
        Objects.requireNonNull(quote, "quote must not be null");
        Objects.requireNonNull(provenanceFingerprint, "provenanceFingerprint must not be null");
        Objects.requireNonNull(bindingState, "bindingState must not be null");
        if (quote.isBlank() || quote.length() > MAX_QUOTE_LENGTH) {
            throw new IllegalArgumentException("quote must be 1.." + MAX_QUOTE_LENGTH + " characters");
        }
    }
}
