package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathOrchestration;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathProgress;
import dev.vlfors.chainnews.causality.causalpaths.CausalPathRequest;
import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

/** Idempotent public scheduling facade; material changes produce a new deterministic job. */
public final class ScheduleCausalPath implements CausalPathOrchestration {
    private final CausalPathWorkStore store;
    private final CausalityClock clock;

    public ScheduleCausalPath(CausalPathWorkStore store, CausalityClock clock) {
        this.store = store;
        this.clock = clock;
    }

    @Override
    public ScheduleOutcome schedule(CausalPathRequest request) {
        var key =
                "causal-path-job-v1|" + request.source() + "|" + request.target() + "|" + request.materialFingerprint();
        var jobId = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        return store.enqueue(jobId, request, clock.now()) ? ScheduleOutcome.SCHEDULED : ScheduleOutcome.DUPLICATE;
    }

    @Override
    public Optional<CausalPathProgress> find(UUID jobId) {
        return store.find(jobId);
    }
}
