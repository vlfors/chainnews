package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateSearchRequest;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrievedMentionCandidate;

import java.util.List;

/**
 * Retrieves compatible mention embeddings ordered by cosine similarity.
 */
public interface EventMentionCandidateRetriever {

    List<RetrievedMentionCandidate> findSimilar(CandidateSearchRequest request);
}
