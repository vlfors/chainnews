package dev.vlfors.chainnews.events.internal.application.knowledge;

import dev.vlfors.chainnews.events.internal.application.port.KnowledgeHypothesisLedger;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeVerifier;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

public class VerifyKnowledgeHypothesis {
    private final KnowledgeHypothesisLedger ledger;
    private final KnowledgeVerifier verifier;
    private final Clock clock;
    private final Duration lease;
    private final Duration retryDelay;

    public VerifyKnowledgeHypothesis(
            KnowledgeHypothesisLedger ledger,
            KnowledgeVerifier verifier,
            Clock clock,
            Duration lease,
            Duration retryDelay) {
        this.ledger = ledger;
        this.verifier = verifier;
        this.clock = clock;
        this.lease = lease;
        this.retryDelay = retryDelay;
        if (lease.isNegative() || lease.isZero() || retryDelay.isNegative() || retryDelay.isZero()) {
            throw new IllegalArgumentException("lease and retryDelay must be positive");
        }
    }

    public Outcome runOnce() {
        var claim = ledger.claim(clock.instant(), lease);
        if (claim.isEmpty()) return Outcome.IDLE;
        var value = claim.orElseThrow();
        try {
            var result = verifier.verify(value.hypothesis());
            ledger.resolve(value, result.outcome(), result.provenance(), clock.instant(), UUID.randomUUID());
            return Outcome.RESOLVED;
        } catch (KnowledgeVerifier.RetryableFailure failure) {
            ledger.retry(value, failure.code(), clock.instant().plus(retryDelay));
            return Outcome.RETRY_SCHEDULED;
        }
    }

    public enum Outcome {
        IDLE,
        RESOLVED,
        RETRY_SCHEDULED
    }
}
