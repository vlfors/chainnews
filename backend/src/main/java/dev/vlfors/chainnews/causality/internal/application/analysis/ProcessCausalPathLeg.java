package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismLegReviewer;

import java.time.Duration;

public final class ProcessCausalPathLeg {
    public enum Outcome {
        IDLE,
        COMPLETED,
        WAITING,
        RETRY_SCHEDULED
    }

    private final CausalPathWorkStore store;
    private final MechanismLegReviewer reviewer;
    private final CausalityClock clock;
    private final Duration lease;
    private final Duration retry;
    private final int maxAttempts;

    public ProcessCausalPathLeg(
            CausalPathWorkStore store,
            MechanismLegReviewer reviewer,
            CausalityClock clock,
            Duration lease,
            Duration retry,
            int maxAttempts) {
        this.store = store;
        this.reviewer = reviewer;
        this.clock = clock;
        this.lease = lease;
        this.retry = retry;
        this.maxAttempts = maxAttempts;
    }

    public Outcome runOnce() {
        var claimed = store.claimLeg(clock.now(), lease);
        if (claimed.isEmpty()) return Outcome.IDLE;
        var claim = claimed.orElseThrow();
        try {
            return switch (reviewer.review(claim.leg())) {
                case MechanismLegReviewer.Result.Completed completed -> {
                    store.completeLeg(claim, completed.verdict(), clock.now());
                    yield Outcome.COMPLETED;
                }
                case MechanismLegReviewer.Result.Pending pending -> {
                    store.deferLeg(claim, pending.reason(), clock.now().plus(retry));
                    yield Outcome.WAITING;
                }
            };
        } catch (RuntimeException failure) {
            store.failLeg(
                    claim,
                    ProcessCausalPathPlanning.code(failure),
                    clock.now().plus(CausalRetryBackoff.forJob(retry, claim.attemptCount())),
                    maxAttempts);
            return Outcome.RETRY_SCHEDULED;
        }
    }
}
