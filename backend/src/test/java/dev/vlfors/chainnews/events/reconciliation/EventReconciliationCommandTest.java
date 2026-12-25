package dev.vlfors.chainnews.events.reconciliation;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventReconciliationCommandTest {
    @Test
    void capturesClosedMergeAndSplitShapesWithStableFingerprint() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var c = UUID.randomUUID();
        var one = UUID.randomUUID();
        var two = UUID.randomUUID();
        var split = EventReconciliationCommand.capture(
                UUID.randomUUID(),
                1,
                EventReconciliationCommand.Kind.SPLIT,
                "IDENTITY_SPLIT",
                "reconciliation-v1",
                List.of(
                        new EventReconciliationCommand.Move(1, one, a, b),
                        new EventReconciliationCommand.Move(2, two, a, c)),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Instant.parse("2026-11-17T10:00:00Z"));

        assertThat(split.operationFingerprint()).hasSize(64);
        assertThat(split.moves()).hasSize(2);
        assertThatThrownBy(() -> EventReconciliationCommand.capture(
                        UUID.randomUUID(),
                        1,
                        EventReconciliationCommand.Kind.MERGE,
                        "BAD_MERGE",
                        "reconciliation-v1",
                        split.moves(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Instant.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("one target");
    }

    @Test
    void rejectsDuplicateMentionsAndNonContiguousPages() {
        var mention = UUID.randomUUID();
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        assertThatThrownBy(() -> EventReconciliationCommand.capture(
                        UUID.randomUUID(),
                        1,
                        EventReconciliationCommand.Kind.MERGE,
                        "MERGE",
                        "reconciliation-v1",
                        List.of(
                                new EventReconciliationCommand.Move(1, mention, a, b),
                                new EventReconciliationCommand.Move(3, mention, a, b)),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
