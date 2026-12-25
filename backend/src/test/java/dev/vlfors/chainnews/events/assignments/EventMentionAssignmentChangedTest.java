package dev.vlfors.chainnews.events.assignments;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventMentionAssignmentChangedTest {

    @Test
    void onlyAssignedChangesMayExposeANewCanonicalEvent() {
        assertThatThrownBy(() -> change(EventAssignmentState.UNASSIGNED, Optional.of(UUID.randomUUID())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("only ASSIGNED may contain newEventId");
        assertThatThrownBy(() -> change(EventAssignmentState.ASSIGNED, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("only ASSIGNED may contain newEventId");
    }

    private static EventMentionAssignmentChanged change(EventAssignmentState state, Optional<UUID> eventId) {
        return new EventMentionAssignmentChanged(
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                1,
                state,
                Optional.empty(),
                eventId,
                "TEST",
                "assignment-policy-v1",
                "a".repeat(64),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-15T10:00:00Z"));
    }
}
