package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Unique Event candidate with every supporting hit from the retrieval snapshot.
 */
public record CandidateEvent(
        UUID eventId,
        List<SupportingMention> supportingMentions,
        double maxSimilarity,
        int minRank,
        long eventMembershipVersion) {

    public CandidateEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        supportingMentions =
                List.copyOf(Objects.requireNonNull(supportingMentions, "supportingMentions must not be null"));
        if (supportingMentions.isEmpty()) {
            throw new IllegalArgumentException("supportingMentions must not be empty");
        }
        if (!Double.isFinite(maxSimilarity) || maxSimilarity < -1.0 || maxSimilarity > 1.0) {
            throw new IllegalArgumentException("maxSimilarity must be finite and between -1 and 1");
        }
        if (minRank <= 0) {
            throw new IllegalArgumentException("minRank must be positive");
        }
        if (eventMembershipVersion < 0) {
            throw new IllegalArgumentException("eventMembershipVersion must not be negative");
        }
        validateSupportingMentions(supportingMentions, maxSimilarity, minRank);
    }

    private static void validateSupportingMentions(
            List<SupportingMention> mentions, double declaredMaxSimilarity, int declaredMinRank) {
        var mentionIds = new HashSet<UUID>();
        var ranks = new HashSet<Integer>();
        var actualMaxSimilarity = -1.0;
        var actualMinRank = Integer.MAX_VALUE;
        var previousRank = 0;
        for (var mention : mentions) {
            Objects.requireNonNull(mention, "supportingMentions must not contain null");
            if (!mentionIds.add(mention.mentionId())) {
                throw new IllegalArgumentException("supportingMentions must have unique mention IDs");
            }
            if (!ranks.add(mention.rank())) {
                throw new IllegalArgumentException("supportingMentions must have unique ranks");
            }
            if (mention.rank() <= previousRank) {
                throw new IllegalArgumentException("supportingMentions must be ordered by rank");
            }
            previousRank = mention.rank();
            actualMaxSimilarity = Math.max(actualMaxSimilarity, mention.similarity());
            actualMinRank = Math.min(actualMinRank, mention.rank());
        }
        if (Double.compare(actualMaxSimilarity, declaredMaxSimilarity) != 0) {
            throw new IllegalArgumentException("maxSimilarity must match supportingMentions");
        }
        if (actualMinRank != declaredMinRank) {
            throw new IllegalArgumentException("minRank must match supportingMentions");
        }
    }
}
