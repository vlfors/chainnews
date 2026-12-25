package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.DiscoveryChannel;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface CandidateGenerationStore {
    void lockConfiguration(long expectedGeneration, Fingerprint expectedFingerprint);

    long lockTarget(UUID targetEventId);

    Optional<ActiveGeneration> active(UUID targetEventId);
    /**
     * A REL-83 refresh asked for a new manifest of this target and no later run of the same target exists.
     * A higher generation that belongs to another target does not count.
     */
    default boolean refreshNeedsManifest(UUID targetEventId) {
        return false;
    }

    void replace(Replacement replacement);

    record ActiveGeneration(
            UUID runId,
            Fingerprint targetFactsFingerprint,
            Fingerprint configFingerprint,
            Fingerprint poolFingerprint,
            String searchVersion,
            Map<UUID, Fingerprint> selectedEvaluations) {
        public ActiveGeneration {
            selectedEvaluations = Map.copyOf(selectedEvaluations);
        }
    }

    /** {@code origin}: SEARCH, ARTICLE_CLAIM or SEARCH+ARTICLE_CLAIM. */
    record SelectedPair(
            CandidateEventFacts source,
            CandidateSignals signals,
            int rank,
            Fingerprint evaluationFingerprint,
            String origin,
            List<DiscoveryChannel> channels) {
        public static final String SEARCH = "SEARCH";
        public static final String ARTICLE_CLAIM = "ARTICLE_CLAIM";
        public static final String SEARCH_AND_ARTICLE_CLAIM = "SEARCH+ARTICLE_CLAIM";
        public static final String PROPOSITION = "PROPOSITION";
        public static final String UNKNOWN_TIME = "UNKNOWN_TIME";
        public static final String IMPACT_EXPOSURE = "IMPACT_EXPOSURE";

        public SelectedPair(
                CandidateEventFacts source, CandidateSignals signals, int rank, Fingerprint evaluationFingerprint) {
            this(
                    source,
                    signals,
                    rank,
                    evaluationFingerprint,
                    SEARCH,
                    List.of(DiscoveryChannel.legacy(SEARCH, rank, signals, evaluationFingerprint, true)));
        }

        public SelectedPair(
                CandidateEventFacts source,
                CandidateSignals signals,
                int rank,
                Fingerprint evaluationFingerprint,
                String origin) {
            this(
                    source,
                    signals,
                    rank,
                    evaluationFingerprint,
                    origin,
                    channels(origin, rank, signals, evaluationFingerprint));
        }

        public SelectedPair {
            channels = List.copyOf(channels);
            if (channels.isEmpty()) throw new IllegalArgumentException("selected pair needs discovery channels");
        }

        private static List<DiscoveryChannel> channels(
                String origin, int rank, CandidateSignals signals, Fingerprint fingerprint) {
            return DiscoveryChannel.legacyAll(origin, rank, signals, fingerprint, true);
        }
    }

    /**
     * {@code ranked} lists the selected pairs first: {@code selectedCount} of them, the search top-K
     * followed by {@code claimSourceCount} article-claim pairs, then the retained not-selected ones.
     */
    record Replacement(
            UUID runId,
            UUID targetEventId,
            long dirtyRevision,
            CandidateEventFacts target,
            long configGeneration,
            String searchVersion,
            Fingerprint configFingerprint,
            Fingerprint poolFingerprint,
            Object configSnapshot,
            int poolSizeBefore,
            int poolSizeAfter,
            boolean poolTruncated,
            int topK,
            int auditTopM,
            List<SelectedPair> ranked,
            Map<String, Long> ineligibleCounts,
            Map<UUID, String> removalReasons,
            UUID correlationId,
            UUID causationId,
            int selectedCount,
            int claimSourceCount,
            int supplementalSourceCount,
            Map<String, Object> funnel) {
        public Replacement {
            ranked = List.copyOf(ranked);
            ineligibleCounts = Map.copyOf(ineligibleCounts);
            removalReasons = Map.copyOf(removalReasons);
            funnel = Map.copyOf(funnel);
            if (selectedCount < 0
                    || selectedCount > ranked.size()
                    || claimSourceCount < 0
                    || supplementalSourceCount < 0
                    || claimSourceCount + supplementalSourceCount > selectedCount) {
                throw new IllegalArgumentException("invalid selected and claim source counts");
            }
        }

        /** Search-only replacement: the first {@code min(topK, ranked)} pairs are selected. */
        public Replacement(
                UUID runId,
                UUID targetEventId,
                long dirtyRevision,
                CandidateEventFacts target,
                long configGeneration,
                String searchVersion,
                Fingerprint configFingerprint,
                Fingerprint poolFingerprint,
                Object configSnapshot,
                int poolSizeBefore,
                int poolSizeAfter,
                boolean poolTruncated,
                int topK,
                int auditTopM,
                List<SelectedPair> ranked,
                Map<String, Long> ineligibleCounts,
                Map<UUID, String> removalReasons,
                UUID correlationId,
                UUID causationId) {
            this(
                    runId,
                    targetEventId,
                    dirtyRevision,
                    target,
                    configGeneration,
                    searchVersion,
                    configFingerprint,
                    poolFingerprint,
                    configSnapshot,
                    poolSizeBefore,
                    poolSizeAfter,
                    poolTruncated,
                    topK,
                    auditTopM,
                    ranked,
                    ineligibleCounts,
                    removalReasons,
                    correlationId,
                    causationId,
                    Math.min(topK, ranked.size()),
                    0,
                    0,
                    Map.of());
        }
    }
}
