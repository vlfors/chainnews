package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.analysisresults.CausalHypothesisLedger;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.OpenCandidateHydrationStore;
import dev.vlfors.chainnews.causality.internal.application.port.OpenHypothesisSnapshotFactory;

import java.time.Duration;

public final class HydrateOpenCandidate {
    public enum Outcome {
        IDLE,
        REGISTERED,
        RETRY_SCHEDULED
    }

    private final OpenCandidateHydrationStore store;
    private final OpenHypothesisSnapshotFactory snapshots;
    private final CausalHypothesisLedger ledger;
    private final CausalityClock clock;
    private final Duration lease;
    private final Duration retryBaseDelay;
    private final int maxAttempts;

    public HydrateOpenCandidate(
            OpenCandidateHydrationStore store,
            OpenHypothesisSnapshotFactory snapshots,
            CausalHypothesisLedger ledger,
            CausalityClock clock,
            Duration lease,
            Duration retryBaseDelay,
            int maxAttempts) {
        this.store = store;
        this.snapshots = snapshots;
        this.ledger = ledger;
        this.clock = clock;
        this.lease = lease;
        this.retryBaseDelay = retryBaseDelay;
        this.maxAttempts = maxAttempts;
    }

    public Outcome runOnce() {
        var claimed = store.claim(clock.now(), lease);
        if (claimed.isEmpty()) return Outcome.IDLE;
        var candidate = claimed.orElseThrow();
        try {
            var snapshot = snapshots.capture(candidate);
            ledger.register(snapshot, clock.now());
            store.complete(candidate, snapshot.hypothesisId(), clock.now());
            return Outcome.REGISTERED;
        } catch (RuntimeException failure) {
            store.fail(
                    candidate,
                    errorCode(failure),
                    clock.now(),
                    CausalRetryBackoff.forJob(retryBaseDelay, candidate.attemptCount()),
                    maxAttempts);
            return Outcome.RETRY_SCHEDULED;
        }
    }

    private static String errorCode(RuntimeException failure) {
        var name = failure.getClass()
                .getSimpleName()
                .replaceAll("[^A-Za-z0-9_]", "_")
                .toUpperCase();
        return (name.isEmpty() ? "HYDRATION_FAILED" : name).substring(0, Math.min(64, name.length()));
    }
}
