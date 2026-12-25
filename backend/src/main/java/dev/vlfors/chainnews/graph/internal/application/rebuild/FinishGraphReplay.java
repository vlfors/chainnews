package dev.vlfors.chainnews.graph.internal.application.rebuild;

import dev.vlfors.chainnews.graph.internal.application.port.GraphClock;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;

/**
 * Last rebuild step: while readiness is REPLAYING the online projector consumes the messages queued
 * during the rebuild; once it reaches the captured target the run turns READY. Idempotent and safe
 * to run from any instance; a superseded run never changes readiness.
 */
public final class FinishGraphReplay {
    private final GraphRebuildStore rebuilds;
    private final ReplayProgress progress;
    private final GraphClock clock;

    public FinishGraphReplay(GraphRebuildStore rebuilds, ReplayProgress progress, GraphClock clock) {
        this.rebuilds = rebuilds;
        this.progress = progress;
        this.clock = clock;
    }

    public Outcome check() {
        var replaying = rebuilds.replaying();
        if (replaying.isEmpty()) return new Outcome(Status.IDLE, 0);
        var run = replaying.get();
        var remaining = progress.remaining(run.target());
        if (remaining > 0) return new Outcome(Status.REPLAYING, remaining);
        return rebuilds.markReady(run.runId(), clock.now())
                ? new Outcome(Status.READY, 0)
                : new Outcome(Status.SUPERSEDED, 0);
    }

    public enum Status {
        IDLE,
        REPLAYING,
        READY,
        SUPERSEDED
    }

    public record Outcome(Status status, long remaining) {}
}
