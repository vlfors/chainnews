package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;

import java.util.List;
import java.util.Objects;

/**
 * Auditable output of one successful candidate-mention search.
 */
public record CandidateMentionRetrievalResult(
        EventMentionEmbeddingIdentity sourceIdentity,
        EventType sourceEventType,
        CandidateRetrievalPolicy policy,
        List<RetrievedMentionCandidate> hits,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {

    public CandidateMentionRetrievalResult {
        Objects.requireNonNull(sourceIdentity, "sourceIdentity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        hits = List.copyOf(Objects.requireNonNull(hits, "hits must not be null"));
        rawTypeLabel = rawTypeLabel == null && sourceEventType != null ? sourceEventType.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (rawTypeLabel.isEmpty() || classificationState.isEmpty() || classificationVersion <= 0) {
            throw new IllegalArgumentException("classification metadata must be present");
        }
    }

    public CandidateMentionRetrievalResult(
            EventMentionEmbeddingIdentity sourceIdentity,
            EventType sourceEventType,
            CandidateRetrievalPolicy policy,
            List<RetrievedMentionCandidate> hits) {
        this(
                sourceIdentity,
                sourceEventType,
                policy,
                hits,
                sourceEventType == null ? "UNCLASSIFIED" : sourceEventType.name(),
                sourceEventType == null ? "UNCLASSIFIED" : "MAPPED",
                sourceIdentity.classificationVersion());
    }
}
