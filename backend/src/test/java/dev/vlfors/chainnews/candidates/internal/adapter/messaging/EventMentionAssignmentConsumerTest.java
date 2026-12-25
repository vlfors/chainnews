package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateMentionAssignmentStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSemanticHypothesisStore;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateTypePolicy;
import dev.vlfors.chainnews.events.assignments.EventAssignmentState;
import dev.vlfors.chainnews.events.assignments.EventMentionAssignmentChanged;
import dev.vlfors.chainnews.events.causalendpoints.CausalEndpointDiscoveryReader;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EventMentionAssignmentConsumerTest {
    private final CandidateMentionAssignmentStore assignments = mock(CandidateMentionAssignmentStore.class);
    private final CandidateSemanticHypothesisStore hypotheses = mock(CandidateSemanticHypothesisStore.class);
    private final CausalEndpointDiscoveryReader discovery = mock(CausalEndpointDiscoveryReader.class);
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void mappedUnassignedMentionUsesBoundedImpactDiscovery() {
        var message = change(EventAssignmentState.UNASSIGNED, Optional.empty());
        var search = new CausalEndpointDiscoveryReader.SearchResult(
                message.mentionId(), "0/1", 50, 0, 0, "COMPLETED", List.of());
        when(assignments.apply(message.messageId(), message))
                .thenReturn(CandidateMentionAssignmentStore.Outcome.APPLIED);
        when(discovery.impact(eq(message.mentionId()), eq(50), any())).thenReturn(search);

        consumer().consume(json.writeValueAsString(message));

        verify(discovery).impact(eq(message.mentionId()), eq(50), any());
        verify(hypotheses)
                .applyImpact(
                        any(),
                        eq(search),
                        eq(10),
                        eq(message.correlationId()),
                        eq(message.messageId()),
                        eq(message.occurredAt()));
    }

    @Test
    void assignedMentionStaysOnTheCanonicalImpactPath() {
        var message = change(EventAssignmentState.ASSIGNED, Optional.of(UUID.randomUUID()));
        when(assignments.apply(message.messageId(), message))
                .thenReturn(CandidateMentionAssignmentStore.Outcome.APPLIED);

        consumer().consume(json.writeValueAsString(message));

        verify(discovery, never()).impact(any(), eq(50), any());
        verify(hypotheses, never()).applyImpact(any(), any(), eq(10), any(), any(), any());
    }

    private EventMentionAssignmentConsumer consumer() {
        return new EventMentionAssignmentConsumer(
                assignments,
                hypotheses,
                discovery,
                json,
                false,
                20,
                100,
                0.75,
                true,
                10,
                50,
                new CandidateTypePolicy());
    }

    private static EventMentionAssignmentChanged change(EventAssignmentState state, Optional<UUID> eventId) {
        var message = UUID.randomUUID();
        return new EventMentionAssignmentChanged(
                message,
                EventMentionAssignmentChanged.CURRENT_SCHEMA_VERSION,
                UUID.randomUUID(),
                1,
                state,
                Optional.empty(),
                eventId,
                "FIXTURE",
                "fixture-v1",
                "a".repeat(64),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-22T12:00:00Z"));
    }
}
