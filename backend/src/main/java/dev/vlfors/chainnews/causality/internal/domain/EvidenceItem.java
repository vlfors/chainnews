package dev.vlfors.chainnews.causality.internal.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Grounded statement of one Event membership; {@code evidenceId} is its provenance fingerprint.
 * With {@code claim} it is a {@code RELATION_CLAIM}: an article's claim that one Event of the pair
 * caused the other; {@code statement} is then the verbatim quote and {@code mentionId} the claim's
 * cause mention. A claim records what an article says, not a fact.
 */
public record EvidenceItem(
        UUID eventId,
        UUID mentionId,
        UUID articleId,
        String publisher,
        Instant publishedAt,
        String language,
        String statement,
        String provenanceFingerprint,
        Claim claim,
        Provenance provenance) {
    public static final String MENTION = "MENTION";
    public static final String RELATION_CLAIM = "RELATION_CLAIM";

    public EvidenceItem {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(publisher, "publisher must not be null");
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        Objects.requireNonNull(language, "language must not be null");
        Objects.requireNonNull(statement, "statement must not be null");
        CausalFingerprint.require(provenanceFingerprint, "provenanceFingerprint");
        if (claim != null && !eventId.equals(claim.causeEventId()) && !eventId.equals(claim.effectEventId())) {
            throw new IllegalArgumentException("a relation claim item belongs to one of its Events");
        }
    }

    public EvidenceItem(
            UUID eventId,
            UUID mentionId,
            UUID articleId,
            String publisher,
            Instant publishedAt,
            String language,
            String statement,
            String provenanceFingerprint) {
        this(
                eventId,
                mentionId,
                articleId,
                publisher,
                publishedAt,
                language,
                statement,
                provenanceFingerprint,
                null,
                null);
    }

    public EvidenceItem(
            UUID eventId,
            UUID mentionId,
            UUID articleId,
            String publisher,
            Instant publishedAt,
            String language,
            String statement,
            String provenanceFingerprint,
            Claim claim) {
        this(
                eventId,
                mentionId,
                articleId,
                publisher,
                publishedAt,
                language,
                statement,
                provenanceFingerprint,
                claim,
                null);
    }

    public String evidenceId() {
        return provenanceFingerprint;
    }

    public String kind() {
        return claim == null ? MENTION : RELATION_CLAIM;
    }

    /** {@code kind}: EXPLICIT or IMPLIED; {@code attribution}: AUTHOR or ATTRIBUTED. */
    public record Claim(
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            String kind,
            String cue,
            String attribution,
            String attributedTo,
            boolean hedged,
            String mechanism,
            int contractVersion,
            Boolean authorPresentsAsExplanation,
            String polarity,
            String bindingState,
            boolean canonicalEvidence) {
        public Claim(
                UUID claimId,
                UUID causeEventId,
                UUID effectEventId,
                String kind,
                String cue,
                String attribution,
                String attributedTo,
                boolean hedged,
                String mechanism) {
            this(
                    claimId,
                    causeEventId,
                    effectEventId,
                    kind,
                    cue,
                    attribution,
                    attributedTo,
                    hedged,
                    mechanism,
                    1,
                    null,
                    null,
                    "LEGACY_BOUND",
                    true);
        }

        public Claim(
                UUID claimId,
                UUID causeEventId,
                UUID effectEventId,
                String kind,
                String cue,
                String attribution,
                String attributedTo,
                boolean hedged,
                String mechanism,
                int contractVersion,
                Boolean authorPresentsAsExplanation,
                String polarity) {
            this(
                    claimId,
                    causeEventId,
                    effectEventId,
                    kind,
                    cue,
                    attribution,
                    attributedTo,
                    hedged,
                    mechanism,
                    contractVersion,
                    authorPresentsAsExplanation,
                    polarity,
                    contractVersion == 2 ? "BOUND" : "LEGACY_BOUND",
                    true);
        }

        public Claim {
            Objects.requireNonNull(claimId, "claimId must not be null");
            Objects.requireNonNull(causeEventId, "causeEventId must not be null");
            Objects.requireNonNull(effectEventId, "effectEventId must not be null");
            Objects.requireNonNull(kind, "kind must not be null");
            Objects.requireNonNull(cue, "cue must not be null");
            Objects.requireNonNull(attribution, "attribution must not be null");
            Objects.requireNonNull(bindingState, "bindingState must not be null");
            if (causeEventId.equals(effectEventId)) throw new IllegalArgumentException("a claim joins two Events");
        }

        /** Canonical text for fingerprints: everything the model sees about the claim. */
        public String canonical() {
            var legacy = String.join(
                    "|",
                    claimId.toString(),
                    causeEventId.toString(),
                    effectEventId.toString(),
                    kind,
                    cue,
                    attribution,
                    String.valueOf(attributedTo),
                    String.valueOf(hedged),
                    String.valueOf(mechanism));
            if (contractVersion != 2) return legacy;
            return legacy + "|proposition|" + authorPresentsAsExplanation + "|" + polarity + "|" + contractVersion + "|"
                    + bindingState + "|" + canonicalEvidence;
        }

        /** Lexical kind is audit metadata. It does not choose an evidence level. */
        public boolean decidesEvidenceLevel() {
            return false;
        }
    }

    /** Exact bounded source span; null only for payloads persisted before dossier v3. */
    public record Provenance(String contentHash, Integer startOffset, Integer endOffset, String quoteHash) {
        public boolean complete() {
            return contentHash != null
                    && contentHash.matches("[0-9a-f]{64}")
                    && startOffset != null
                    && endOffset != null
                    && startOffset >= 0
                    && endOffset > startOffset
                    && quoteHash != null
                    && quoteHash.matches("[0-9a-f]{64}");
        }
    }
}
