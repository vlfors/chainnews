package dev.vlfors.chainnews.candidates.targetsets;

import java.util.Objects;
import java.util.List;
import java.util.UUID;

/** One selected directed pair {@code source -> target} as of a specific target run. */
public record CandidateTargetSetPair(
        UUID candidateId,
        UUID sourceEventId,
        long lifecycleVersion,
        String evaluationFingerprint,
        int rank,
        long sourceEventFactsVersion,
        long sourceMembershipVersion,
        long sourceSnapshotVersion,
        String sourceFactsFingerprint,
        CandidatePairSignals signals,
        String origin,
        List<CandidateDiscoveryChannel> channels) {
    /** Entity search found the pair. */
    public static final String SEARCH = "SEARCH";
    /** An article claims the source caused the target; entity, type and window rules were not applied. */
    public static final String ARTICLE_CLAIM = "ARTICLE_CLAIM";

    public static final String SEARCH_AND_ARTICLE_CLAIM = "SEARCH+ARTICLE_CLAIM";
    /** REL-68: a positive semantic proposition, not a lexical claim. */
    public static final String PROPOSITION = "PROPOSITION";
    /** REL-71: retrieved without a stated interval, outside the temporal window. */
    public static final String UNKNOWN_TIME = "UNKNOWN_TIME";

    public static final String IMPACT_EXPOSURE = "IMPACT_EXPOSURE";

    public CandidateTargetSetPair(
            UUID candidateId,
            UUID sourceEventId,
            long lifecycleVersion,
            String evaluationFingerprint,
            int rank,
            long sourceEventFactsVersion,
            long sourceMembershipVersion,
            long sourceSnapshotVersion,
            String sourceFactsFingerprint,
            CandidatePairSignals signals) {
        this(
                candidateId,
                sourceEventId,
                lifecycleVersion,
                evaluationFingerprint,
                rank,
                sourceEventFactsVersion,
                sourceMembershipVersion,
                sourceSnapshotVersion,
                sourceFactsFingerprint,
                signals,
                SEARCH,
                List.of());
    }

    public CandidateTargetSetPair(
            UUID candidateId,
            UUID sourceEventId,
            long lifecycleVersion,
            String evaluationFingerprint,
            int rank,
            long sourceEventFactsVersion,
            long sourceMembershipVersion,
            long sourceSnapshotVersion,
            String sourceFactsFingerprint,
            CandidatePairSignals signals,
            String origin) {
        this(
                candidateId,
                sourceEventId,
                lifecycleVersion,
                evaluationFingerprint,
                rank,
                sourceEventFactsVersion,
                sourceMembershipVersion,
                sourceSnapshotVersion,
                sourceFactsFingerprint,
                signals,
                origin,
                List.of());
    }

    public CandidateTargetSetPair {
        // Manifests written before article-claim sources carry no origin.
        origin = origin == null ? SEARCH : origin;
        channels = channels == null ? List.of() : List.copyOf(channels);
        if (!origin.equals(SEARCH)
                && !origin.equals(ARTICLE_CLAIM)
                && !origin.equals(SEARCH_AND_ARTICLE_CLAIM)
                && !origin.equals(PROPOSITION)
                && !origin.equals(UNKNOWN_TIME)
                && !origin.equals(IMPACT_EXPOSURE)
                && !origin.equals("PROPOSITION_PENDING_BINDING")
                && !origin.endsWith("+" + IMPACT_EXPOSURE)) {
            throw new IllegalArgumentException("unknown pair origin: " + origin);
        }
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        if (lifecycleVersion <= 0 || rank <= 0 || sourceEventFactsVersion <= 0 || sourceMembershipVersion < 0) {
            throw new IllegalArgumentException("invalid target-set pair versions");
        }
        Objects.requireNonNull(evaluationFingerprint, "evaluationFingerprint must not be null");
        Objects.requireNonNull(sourceFactsFingerprint, "sourceFactsFingerprint must not be null");
        Objects.requireNonNull(signals, "signals must not be null");
    }
}
