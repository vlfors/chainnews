package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface KnowledgeHypothesisLedger {
    AppendOutcome append(KnowledgeHypothesis hypothesis, UUID correlationId, UUID causationId);

    Optional<KnowledgeHypothesis> find(UUID hypothesisId);

    Optional<Claim> claim(Instant now, Duration lease);

    AppendOutcome resolve(
            Claim claim,
            KnowledgeHypothesis.Status outcome,
            KnowledgeHypothesis.Verification provenance,
            Instant at,
            UUID correlationId);

    void retry(Claim claim, String errorCode, Instant availableAt);

    enum AppendOutcome {
        APPLIED,
        UNCHANGED,
        STALE
    }

    record Claim(KnowledgeHypothesis hypothesis, UUID token, int attemptCount) {
        public Claim {
            if (hypothesis.status() != KnowledgeHypothesis.Status.QUEUED) {
                throw new IllegalArgumentException("only a queued hypothesis can be claimed");
            }
            if (attemptCount < 0) throw new IllegalArgumentException("attemptCount must not be negative");
        }
    }
}
