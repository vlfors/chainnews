package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionCandidateRetriever;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Stateless candidate-retrieval entry point.
 *
 * <p><strong>Concurrency practice seam:</strong> multiple workers may invoke
 * this singleton concurrently. Keep it stateless; retries and worker pools
 * belong to an outer orchestration layer.</p>
 */
public final class RetrieveCandidateMentions {

    private final CandidateRetrievalPolicy policy;
    private final EventMentionCandidateRetriever retriever;

    public RetrieveCandidateMentions(CandidateRetrievalPolicy policy, EventMentionCandidateRetriever retriever) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.retriever = Objects.requireNonNull(retriever, "retriever must not be null");
    }

    public CandidateMentionRetrievalResult execute(
            EventMentionEmbeddingIdentity sourceIdentity, EventType sourceEventType) {
        Objects.requireNonNull(sourceIdentity, "sourceIdentity must not be null");
        var request = CandidateSearchRequest.from(sourceIdentity, sourceEventType, policy);
        var hits = List.copyOf(
                Objects.requireNonNull(retriever.findSimilar(request), "retriever result must not be null"));
        validate(hits, sourceIdentity.mentionId());
        return new CandidateMentionRetrievalResult(sourceIdentity, sourceEventType, policy, hits);
    }

    public CandidateMentionRetrievalResult execute(
            EventMentionEmbeddingIdentity sourceIdentity, MentionResolutionFacts sourceFacts) {
        Objects.requireNonNull(sourceIdentity, "sourceIdentity must not be null");
        Objects.requireNonNull(sourceFacts, "sourceFacts must not be null");
        var request = CandidateSearchRequest.from(sourceIdentity, sourceFacts, policy);
        var hits = List.copyOf(
                Objects.requireNonNull(retriever.findSimilar(request), "retriever result must not be null"));
        validate(hits, sourceIdentity.mentionId());
        return new CandidateMentionRetrievalResult(
                sourceIdentity,
                sourceFacts.eventType(),
                policy,
                hits,
                sourceFacts.rawTypeLabel(),
                sourceFacts.classificationState(),
                sourceFacts.classificationVersion());
    }

    private void validate(List<RetrievedMentionCandidate> hits, UUID sourceMentionId) {
        if (hits.size() > policy.mentionPoolLimit()) {
            throw new IllegalStateException("retriever returned more hits than mentionPoolLimit");
        }
        var mentionIds = new HashSet<UUID>();
        RetrievedMentionCandidate previous = null;
        for (var index = 0; index < hits.size(); index++) {
            var hit = Objects.requireNonNull(hits.get(index), "hits must not contain null");
            if (hit.mentionId().equals(sourceMentionId)) {
                throw new IllegalStateException("retriever must exclude the source mention");
            }
            if (!mentionIds.add(hit.mentionId())) {
                throw new IllegalStateException("retriever returned a duplicate mention");
            }
            if (hit.rank() != index + 1) {
                throw new IllegalStateException("retriever ranks must be contiguous and start at one");
            }
            if (hit.similarity() < policy.minimumSimilarity()) {
                throw new IllegalStateException("retriever returned a hit below minimumSimilarity");
            }
            if (previous != null && compare(previous, hit) > 0) {
                throw new IllegalStateException("retriever results are not deterministically ordered");
            }
            previous = hit;
        }
    }

    private static int compare(RetrievedMentionCandidate left, RetrievedMentionCandidate right) {
        var bySimilarity = Double.compare(right.similarity(), left.similarity());
        return bySimilarity != 0
                ? bySimilarity
                // Same order as PostgreSQL's uuid (unsigned bytes); UUID.compareTo is signed and disagrees on ties.
                : left.mentionId().toString().compareTo(right.mentionId().toString());
    }
}
