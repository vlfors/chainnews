package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;
import java.util.Objects;

/**
 * Validated statement that the article asserts a causal link between two of its extracted mentions.
 * It records the assertion, not its truth: causal analysis and validation decide about the relation.
 *
 * @param causeMentionIndex  index into {@link ExtractionResult#mentions()}
 * @param effectMentionIndex index into {@link ExtractionResult#mentions()}, different from the cause
 */
public record RelationClaim(
        int causeMentionIndex,
        int effectMentionIndex,
        Kind kind,
        String cue,
        Attribution attribution,
        String attributedTo,
        boolean hedged,
        boolean negated,
        String mechanism,
        List<Evidence> evidence,
        int contractVersion,
        Boolean authorPresentsAsExplanation,
        Polarity polarity,
        String extractorContractVersion) {
    public static final int LEGACY_CONTRACT = 1;
    public static final int PROPOSITION_CONTRACT = 2;
    public static final String EXTRACTOR_CONTRACT_V2 = "relation-proposition-v2";

    /** Lexical claim. Cue and kind are required; they are not a proposition. */
    public RelationClaim(
            int causeMentionIndex,
            int effectMentionIndex,
            Kind kind,
            String cue,
            Attribution attribution,
            String attributedTo,
            boolean hedged,
            boolean negated,
            String mechanism,
            List<Evidence> evidence) {
        this(
                causeMentionIndex,
                effectMentionIndex,
                kind,
                cue,
                attribution,
                attributedTo,
                hedged,
                negated,
                mechanism,
                evidence,
                LEGACY_CONTRACT,
                null,
                null,
                null);
    }

    /** {@code EXPLICIT}: a causal verb or phrase; {@code IMPLIED}: after, following, amid, as. Legacy only. */
    public enum Kind {
        EXPLICIT,
        IMPLIED
    }

    /** REL-68: whether the text presents the explanation or denies it. */
    public enum Polarity {
        SUPPORTS,
        DENIES
    }

    /** {@code AUTHOR}: the article states it; {@code ATTRIBUTED}: the article reports a named source. */
    public enum Attribution {
        AUTHOR,
        ATTRIBUTED
    }

    /** Exact quote of the claim inside one supplied segment. */
    public record Evidence(String segmentId, String quote) {
        public Evidence {
            Objects.requireNonNull(segmentId, "segmentId must not be null");
            Objects.requireNonNull(quote, "quote must not be null");
        }
    }

    public RelationClaim {
        if (causeMentionIndex < 0 || effectMentionIndex < 0 || causeMentionIndex == effectMentionIndex) {
            throw new IllegalArgumentException("claim must link two different mentions");
        }
        if (contractVersion == LEGACY_CONTRACT) {
            Objects.requireNonNull(kind, "kind must not be null");
            Objects.requireNonNull(cue, "cue must not be null");
            if (authorPresentsAsExplanation != null || polarity != null) {
                throw new IllegalArgumentException("a legacy claim has no proposition fields");
            }
        } else if (contractVersion == PROPOSITION_CONTRACT) {
            if (kind != null) throw new IllegalArgumentException("a proposition does not carry a lexical kind");
            Objects.requireNonNull(authorPresentsAsExplanation, "authorPresentsAsExplanation must not be null");
            Objects.requireNonNull(polarity, "polarity must not be null");
            Objects.requireNonNull(extractorContractVersion, "extractorContractVersion must not be null");
            cue = cue == null || cue.isBlank() ? null : cue.strip();
        } else {
            throw new IllegalArgumentException("unsupported relation contract");
        }
        Objects.requireNonNull(attribution, "attribution must not be null");
        if ((attribution == Attribution.ATTRIBUTED) != (attributedTo != null)) {
            throw new IllegalArgumentException("attributedTo is required exactly for ATTRIBUTED claims");
        }
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence must not be null"));
        if (evidence.isEmpty()) {
            throw new IllegalArgumentException("claim needs evidence");
        }
    }

    /** A stored assertion the proposition channel may turn into a candidate. Not an accepted relation. */
    public boolean positiveProposition() {
        return contractVersion == PROPOSITION_CONTRACT
                && Boolean.TRUE.equals(authorPresentsAsExplanation)
                && polarity == Polarity.SUPPORTS
                && !negated;
    }
}
