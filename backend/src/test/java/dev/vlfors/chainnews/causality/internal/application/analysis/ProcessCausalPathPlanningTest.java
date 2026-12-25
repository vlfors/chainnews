package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProcessCausalPathPlanningTest {
    @Test
    void keepsTheFirstSixteenUniqueAlternativesByRank() {
        var source = new UUID(0, 1);
        var target = new UUID(0, 2);
        var request = new CausalPathRequest(
                UUID.randomUUID(),
                new CausalPathRequest.Endpoint(source, 1, 1),
                new CausalPathRequest.Endpoint(target, 1, 1),
                "a".repeat(64),
                UUID.randomUUID(),
                UUID.randomUUID());
        var ranked = IntStream.rangeClosed(1, 17)
                .mapToObj(rank -> alternative(source, target, rank))
                .toList();
        var nominations = new ArrayList<>(ranked.reversed());
        nominations.add(ranked.getFirst());
        var claim = new CausalPathWorkStore.PlanningClaim(UUID.randomUUID(), UUID.randomUUID(), 1, request);
        var lease = Duration.ofMinutes(1);
        var store = mock(CausalPathWorkStore.class);
        when(store.claimPlanning(Instant.EPOCH, lease)).thenReturn(Optional.of(claim));
        var planner = new ProcessCausalPathPlanning(
                store, ignored -> nominations, () -> Instant.EPOCH, lease, Duration.ofSeconds(1), 3);

        assertThat(planner.runOnce()).isEqualTo(ProcessCausalPathPlanning.Outcome.PLANNED);

        verify(store).savePlan(claim, ranked.subList(0, 16), Instant.EPOCH);
    }

    private static CausalPathWorkStore.PathAlternative alternative(UUID source, UUID target, int rank) {
        var middle = new UUID(1, rank);
        return new CausalPathWorkStore.PathAlternative(
                rank,
                List.of(source, middle, target),
                List.of(
                        new CausalPathWorkStore.Leg(1, source, middle, UUID.randomUUID(), "%064x".formatted(rank * 2)),
                        new CausalPathWorkStore.Leg(
                                2, middle, target, UUID.randomUUID(), "%064x".formatted(rank * 2 + 1))),
                "%064x".formatted(rank));
    }
}
