package dev.vlfors.chainnews.events.graphprojection;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventGraphSnapshotTest {
    @Test
    void rejectsDuplicateCanonicalEdges() {
        var eventId = UUID.randomUUID();
        var entityId = UUID.randomUUID();
        var edge = new EventGraphSnapshot.InvolvesEdge(eventId, entityId, "ACTOR");

        assertThatThrownBy(() -> new EventGraphSnapshot(
                        new EventGraphSnapshot.EventNode(
                                eventId,
                                "POLICY_CHANGE",
                                "OCCURRED",
                                Instant.parse("2026-01-01T00:00:00Z"),
                                null,
                                "DAY",
                                null,
                                null,
                                1,
                                1),
                        List.of(new EventGraphSnapshot.EntityNode(entityId, "ORGANIZATION", "Example", 1)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(edge, edge),
                        1,
                        "a".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INVOLVES");
    }
}
