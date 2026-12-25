package dev.vlfors.chainnews.graph.internal.application.rebuild;

import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress.ReplayTarget;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FinishGraphReplayTest {
    private static final UUID RUN = UUID.fromString("00000000-0000-0000-0000-000000000077");
    private static final ReplayTarget TARGET = new ReplayTarget(Map.of("event-graph-snapshot.changed.v1/0", 12L));
    private final Rebuilds rebuilds = new Rebuilds();
    private long remaining;
    private final ReplayProgress progress = new ReplayProgress() {
        @Override
        public ReplayTarget capture() {
            throw new UnsupportedOperationException();
        }

        @Override
        public long remaining(ReplayTarget target) {
            assertThat(target).isEqualTo(TARGET);
            return remaining;
        }
    };
    private final FinishGraphReplay finish = new FinishGraphReplay(rebuilds, progress, () -> Instant.EPOCH);

    @Test
    void idleWithoutReplayingRun() {
        assertThat(finish.check().status()).isEqualTo(FinishGraphReplay.Status.IDLE);
        assertThat(rebuilds.readied).isEmpty();
    }

    @Test
    void staysReplayingUntilProjectorReachesTarget() {
        rebuilds.replaying = Optional.of(new GraphRebuildStore.Replaying(RUN, TARGET, Instant.EPOCH));
        remaining = 3;

        assertThat(finish.check()).isEqualTo(new FinishGraphReplay.Outcome(FinishGraphReplay.Status.REPLAYING, 3));
        assertThat(rebuilds.readied).isEmpty();

        remaining = 0;
        assertThat(finish.check().status()).isEqualTo(FinishGraphReplay.Status.READY);
        assertThat(rebuilds.readied).containsExactly(RUN);
    }

    @Test
    void supersededRunDoesNotTurnReady() {
        rebuilds.replaying = Optional.of(new GraphRebuildStore.Replaying(RUN, TARGET, Instant.EPOCH));
        rebuilds.markReadyResult = false;

        assertThat(finish.check().status()).isEqualTo(FinishGraphReplay.Status.SUPERSEDED);
    }

    private static final class Rebuilds implements GraphRebuildStore {
        Optional<Replaying> replaying = Optional.empty();
        boolean markReadyResult = true;
        final List<UUID> readied = new ArrayList<>();

        @Override
        public UUID acquire(Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void recordExports(UUID runId, Exports exports, Instant at) {}

        @Override
        public void recordPage(UUID runId, Phase phase, int page, int count, String fp, Instant at) {}

        @Override
        public void startReplay(UUID runId, int e, int r, ReplayTarget target, Instant at) {}

        @Override
        public Optional<Replaying> replaying() {
            return replaying;
        }

        @Override
        public boolean markReady(UUID runId, Instant at) {
            if (markReadyResult) readied.add(runId);
            return markReadyResult;
        }

        @Override
        public void fail(UUID runId, String errorCode, Instant at) {}
    }
}
