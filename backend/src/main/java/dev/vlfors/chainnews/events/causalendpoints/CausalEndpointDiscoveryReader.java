package dev.vlfors.chainnews.events.causalendpoints;

import java.util.List;
import java.util.UUID;

/** Public source-grounded retrieval contract for bounded causal hypothesis discovery. */
public interface CausalEndpointDiscoveryReader {
    SearchResult semantic(UUID targetMentionId, int auditLimit, double minimumSimilarity);

    /**
     * Retrieves both directed hypotheses around one changed endpoint using a caller-owned compatibility policy.
     * The events module supplies grounded endpoints and a bounded corpus; it does not own candidate admission rules.
     */
    SearchResult impact(UUID changedMentionId, int auditLimit, TypeCompatibility compatibility);

    @FunctionalInterface
    interface TypeCompatibility {
        double score(String causeType, String effectType);
    }

    record SearchResult(
            UUID targetMentionId,
            String corpusWatermark,
            int auditLimit,
            int consideredCount,
            int eligibleCount,
            String completionCode,
            List<Discovery> discoveries) {
        public SearchResult {
            if (targetMentionId == null) throw new IllegalArgumentException("targetMentionId must not be null");
            if (corpusWatermark == null || corpusWatermark.isBlank()) {
                throw new IllegalArgumentException("corpusWatermark must not be blank");
            }
            if (auditLimit <= 0
                    || consideredCount < 0
                    || eligibleCount < 0
                    || eligibleCount > consideredCount
                    || discoveries.size() > auditLimit
                    || discoveries.size() > eligibleCount) {
                throw new IllegalArgumentException("invalid discovery counts");
            }
            if (completionCode == null || completionCode.isBlank()) {
                throw new IllegalArgumentException("completionCode must not be blank");
            }
            discoveries = List.copyOf(discoveries);
        }
    }

    record Discovery(
            CausalEndpointReference source,
            CausalEndpointReference target,
            double score,
            int rank,
            String corpusWatermark) {
        public Discovery {
            if (!Double.isFinite(score) || score < -1 || score > 1) {
                throw new IllegalArgumentException("score must be a finite cosine similarity");
            }
            if (rank <= 0) throw new IllegalArgumentException("rank must be positive");
            if (corpusWatermark == null || corpusWatermark.isBlank()) {
                throw new IllegalArgumentException("corpusWatermark must not be blank");
            }
        }
    }
}
