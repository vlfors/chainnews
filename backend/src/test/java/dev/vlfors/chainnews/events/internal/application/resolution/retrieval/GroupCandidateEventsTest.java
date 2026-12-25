package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class GroupCandidateEventsTest {

    @Test
    void readsAssignmentsOnceForTheWholeRetrievalSnapshot() {
        var mentionId = UUID.fromString("10000000-0000-0000-0000-000000000001");
        var eventId = UUID.fromString("20000000-0000-0000-0000-000000000001");
        var requestedIds = new AtomicReference<List<UUID>>();
        var service = new GroupCandidateEvents(
                mentionIds -> {
                    requestedIds.set(List.copyOf(mentionIds));
                    return Map.of(mentionId, new ActiveAssignmentSnapshot(mentionId, UUID.randomUUID(), 1, eventId, 3));
                },
                new CandidateEventGrouper());
        var retrieval = new CandidateMentionRetrievalResult(
                new EventMentionEmbeddingIdentity(
                        UUID.randomUUID(), 1, "representation-v1", "a".repeat(64), "test", "model", "model-v1"),
                EventType.ACQUISITION,
                new CandidateRetrievalPolicy(CandidateRetrievalPolicy.VERSION, 10, 100, 0.70),
                List.of(new RetrievedMentionCandidate(mentionId, 0.90, 1)));

        var result = service.execute(retrieval);

        assertThat(requestedIds.get()).containsExactly(mentionId);
        assertThat(result.mentionHits()).hasSize(1);
        assertThat(result.sourceEventType()).isEqualTo(EventType.ACQUISITION);
        assertThat(result.candidateEvents()).extracting(CandidateEvent::eventId).containsExactly(eventId);
        assertThat(result.unassignedHits()).isEmpty();
    }
}
