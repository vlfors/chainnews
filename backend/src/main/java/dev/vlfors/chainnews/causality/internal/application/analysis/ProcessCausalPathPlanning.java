package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.CausalPathWorkStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.causality.internal.application.port.MechanismPathNominator;

import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;

public final class ProcessCausalPathPlanning {
    public enum Outcome {
        IDLE,
        PLANNED,
        RETRY_SCHEDULED
    }

    private final CausalPathWorkStore store;
    private final MechanismPathNominator nominator;
    private final CausalityClock clock;
    private final Duration lease;
    private final Duration retry;
    private final int maxAttempts;

    public ProcessCausalPathPlanning(
            CausalPathWorkStore store,
            MechanismPathNominator nominator,
            CausalityClock clock,
            Duration lease,
            Duration retry,
            int maxAttempts) {
        this.store = store;
        this.nominator = nominator;
        this.clock = clock;
        this.lease = lease;
        this.retry = retry;
        this.maxAttempts = maxAttempts;
    }

    public Outcome runOnce() {
        var claimed = store.claimPlanning(clock.now(), lease);
        if (claimed.isEmpty()) return Outcome.IDLE;
        var claim = claimed.orElseThrow();
        try {
            var unique = new LinkedHashMap<String, CausalPathWorkStore.PathAlternative>();
            nominator.nominate(claim.request()).stream()
                    .sorted(Comparator.comparingInt(CausalPathWorkStore.PathAlternative::rank)
                            .thenComparing(CausalPathWorkStore.PathAlternative::materialFingerprint))
                    .forEach(path -> unique.putIfAbsent(path.materialFingerprint(), path));
            store.savePlan(
                    claim,
                    unique.values().stream()
                            .limit(CausalPathWorkStore.MAX_PATH_ALTERNATIVES)
                            .toList(),
                    clock.now());
            return Outcome.PLANNED;
        } catch (RuntimeException failure) {
            store.failPlanning(
                    claim,
                    code(failure),
                    clock.now().plus(CausalRetryBackoff.forJob(retry, claim.attemptCount())),
                    maxAttempts);
            return Outcome.RETRY_SCHEDULED;
        }
    }

    static String code(RuntimeException failure) {
        var value = failure.getClass()
                .getSimpleName()
                .replaceAll("[^A-Za-z0-9_]", "_")
                .toUpperCase();
        return (value.isBlank() ? "CAUSAL_PATH_FAILED" : value).substring(0, Math.min(64, value.length()));
    }
}
