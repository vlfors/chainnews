package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import java.util.UUID;

public final class FinalizeCausalPath {
    public enum Outcome {
        IDLE,
        COMPLETED,
        NO_CONFIRMED_PATH
    }

    private final CausalPathWorkStore store;
    private final CausalityClock clock;
    private final Duration lease;

    public FinalizeCausalPath(CausalPathWorkStore store, CausalityClock clock, Duration lease) {
        this.store = store;
        this.clock = clock;
        this.lease = lease;
    }

    public Outcome runOnce() {
        var claimed = store.claimFinalization(clock.now(), lease);
        if (claimed.isEmpty()) return Outcome.IDLE;
        var claim = claimed.orElseThrow();
        var selected = claim.alternatives().stream()
                .min(Comparator.comparingInt(CausalPathWorkStore.PathAlternative::rank)
                        .thenComparing(CausalPathWorkStore.PathAlternative::materialFingerprint));
        if (selected.isEmpty()) {
            store.completeWithoutPath(claim, "NO_FULLY_CONFIRMED_ALTERNATIVE", clock.now());
            return Outcome.NO_CONFIRMED_PATH;
        }
        var pathId = UUID.nameUUIDFromBytes(
                ("production-mediated-path-v1|" + claim.request().source().eventId() + "|"
                                + claim.request().target().eventId())
                        .getBytes(StandardCharsets.UTF_8));
        store.complete(claim, selected.orElseThrow(), pathId, clock.now());
        return Outcome.COMPLETED;
    }
}
