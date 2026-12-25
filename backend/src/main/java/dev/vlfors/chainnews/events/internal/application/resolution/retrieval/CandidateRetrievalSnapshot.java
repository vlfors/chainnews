package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Complete retrieval and grouping evidence passed to Event verification.
 */
public record CandidateRetrievalSnapshot(
        EventMentionEmbeddingIdentity sourceIdentity,
        EventType sourceEventType,
        CandidateRetrievalPolicy policy,
        List<RetrievedMentionCandidate> mentionHits,
        List<CandidateEvent> candidateEvents,
        List<RetrievedMentionCandidate> unassignedHits,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {

    public CandidateRetrievalSnapshot {
        Objects.requireNonNull(sourceIdentity, "sourceIdentity must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        mentionHits = copy(mentionHits, "mentionHits");
        candidateEvents = copy(candidateEvents, "candidateEvents");
        unassignedHits = copy(unassignedHits, "unassignedHits");
        validateEvidence(mentionHits, candidateEvents, unassignedHits);
        rawTypeLabel = rawTypeLabel == null && sourceEventType != null ? sourceEventType.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (rawTypeLabel.isEmpty() || classificationState.isEmpty() || classificationVersion <= 0) {
            throw new IllegalArgumentException("classification metadata must be present");
        }
    }

    public CandidateRetrievalSnapshot(
            EventMentionEmbeddingIdentity sourceIdentity,
            EventType sourceEventType,
            CandidateRetrievalPolicy policy,
            List<RetrievedMentionCandidate> mentionHits,
            List<CandidateEvent> candidateEvents,
            List<RetrievedMentionCandidate> unassignedHits) {
        this(
                sourceIdentity,
                sourceEventType,
                policy,
                mentionHits,
                candidateEvents,
                unassignedHits,
                sourceEventType == null ? "UNCLASSIFIED" : sourceEventType.name(),
                sourceEventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    private static <T> List<T> copy(List<T> values, String name) {
        return List.copyOf(Objects.requireNonNull(values, name + " must not be null"));
    }

    private static void validateEvidence(
            List<RetrievedMentionCandidate> mentionHits,
            List<CandidateEvent> candidateEvents,
            List<RetrievedMentionCandidate> unassignedHits) {
        var hitsById = new HashMap<UUID, RetrievedMentionCandidate>();
        for (var hit : mentionHits) {
            Objects.requireNonNull(hit, "mentionHits must not contain null");
            if (hitsById.put(hit.mentionId(), hit) != null) {
                throw new IllegalArgumentException("mentionHits must have unique mention IDs");
            }
        }

        var unassignedIds = new HashSet<UUID>();
        for (var hit : unassignedHits) {
            if (!hit.equals(hitsById.get(hit.mentionId()))) {
                throw new IllegalArgumentException("unassignedHits must be part of mentionHits");
            }
            if (!unassignedIds.add(hit.mentionId())) {
                throw new IllegalArgumentException("unassignedHits must have unique mention IDs");
            }
        }

        var eventIds = new HashSet<UUID>();
        for (var event : candidateEvents) {
            Objects.requireNonNull(event, "candidateEvents must not contain null");
            if (!eventIds.add(event.eventId())) {
                throw new IllegalArgumentException("candidateEvents must have unique event IDs");
            }
            validateSupportingEvidence(event, hitsById, unassignedIds);
        }
    }

    private static void validateSupportingEvidence(
            CandidateEvent event, Map<UUID, RetrievedMentionCandidate> hitsById, Set<UUID> unassignedIds) {
        for (var supporting : event.supportingMentions()) {
            var hit = hitsById.get(supporting.mentionId());
            if (hit == null
                    || hit.rank() != supporting.rank()
                    || Double.compare(hit.similarity(), supporting.similarity()) != 0) {
                throw new IllegalArgumentException("supporting mention must match retrieval evidence");
            }
            if (unassignedIds.contains(supporting.mentionId())) {
                throw new IllegalArgumentException("a mention cannot be assigned and unassigned");
            }
        }
    }
}
