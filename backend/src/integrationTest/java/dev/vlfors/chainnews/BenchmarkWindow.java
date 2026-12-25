package dev.vlfors.chainnews;

import java.time.Duration;
import java.time.Instant;

/**
 * The processing deadline stops new paid work. A zero backlog may then be observed for one quiet
 * window. A non-empty or leased snapshot stays {@code TIMEOUT} and cannot become {@code IDLE}.
 */
final class BenchmarkWindow {
    private final Instant workDeadline;
    private final Duration grace;
    private Instant drainedAt;
    private Instant idleConfirmedAt;
    private boolean confirming;

    BenchmarkWindow(Instant workDeadline, Duration grace) {
        if (workDeadline == null || grace == null || grace.isZero() || grace.isNegative()) {
            throw new IllegalArgumentException("work deadline and a positive grace are required");
        }
        this.workDeadline = workDeadline;
        this.grace = grace;
    }

    private BenchmarkWindow(Duration grace) {
        if (grace == null || grace.isZero() || grace.isNegative()) {
            throw new IllegalArgumentException("a positive grace is required");
        }
        this.workDeadline = null;
        this.grace = grace;
    }

    static BenchmarkWindow unbounded(Duration grace) {
        return new BenchmarkWindow(grace);
    }

    /**
     * {@code progress} is the result of {@link BenchmarkProgress#observe}. {@code backlogZero} is the
     * complete snapshot: nothing runnable, leased, unextracted, or waiting in outbox or review.
     */
    String decide(Instant now, String progress, boolean backlogZero, boolean changed) {
        if (!backlogZero) {
            drainedAt = null;
            if (workDeadline == null) return "CONTINUE";
            if (confirming || !now.isBefore(workDeadline)) return "TIMEOUT";
            return "STALLED".equals(progress) ? "STALLED" : "CONTINUE";
        }
        if (drainedAt == null) drainedAt = now;
        if ("IDLE".equals(progress)) {
            idleConfirmedAt = now;
            return "IDLE";
        }
        if (workDeadline == null) return "CONTINUE";
        if ("STALLED".equals(progress)) return "STALLED";
        if (now.isBefore(workDeadline)) return "CONTINUE";
        confirming = true;
        if (changed) return "TIMEOUT";
        return now.isAfter(workDeadline.plus(grace)) ? "TIMEOUT" : "CONTINUE";
    }

    Outcome outcome(String reason) {
        return new Outcome(reason, workDeadline, drainedAt, idleConfirmedAt, grace);
    }

    record Outcome(String reason, Instant workDeadline, Instant drainedAt, Instant idleConfirmedAt, Duration grace) {}
}
