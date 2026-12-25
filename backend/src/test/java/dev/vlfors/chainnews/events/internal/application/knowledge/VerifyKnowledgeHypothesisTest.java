package dev.vlfors.chainnews.events.internal.application.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.KnowledgeHypothesis;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeHypothesisLedger;
import dev.vlfors.chainnews.events.internal.application.port.KnowledgeVerifier;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class VerifyKnowledgeHypothesisTest {
    @Test
    void timeoutKeepsSemanticStateQueuedAndLaterScriptedVerificationSucceeds() {
        var proposal = KnowledgeHypothesis.proposed(
                UUID.randomUUID(),
                KnowledgeHypothesis.SubjectKind.MENTION,
                UUID.randomUUID(),
                "Named port",
                KnowledgeHypothesis.RelationType.SERVES_REGION,
                "Region One",
                null,
                KnowledgeHypothesis.Origin.MODEL_SUGGESTED,
                "test-model",
                "v1",
                "a".repeat(64),
                "verify port coverage",
                Instant.parse("2026-11-17T10:00:00Z"));
        var ledger = new FakeLedger(proposal.queue(Instant.parse("2026-11-17T10:00:01Z")));
        var calls = new int[1];
        KnowledgeVerifier verifier = queued -> {
            if (calls[0]++ == 0) throw new KnowledgeVerifier.RetryableFailure("TIMEOUT", null);
            return new KnowledgeVerifier.Result(
                    KnowledgeHypothesis.Status.VERIFIED, KnowledgeHypothesisTest.provenance("Region One"));
        };
        var workflow = new VerifyKnowledgeHypothesis(
                ledger,
                verifier,
                Clock.fixed(Instant.parse("2026-11-17T10:01:00Z"), ZoneOffset.UTC),
                Duration.ofMinutes(1),
                Duration.ofSeconds(30));

        assertThat(workflow.runOnce()).isEqualTo(VerifyKnowledgeHypothesis.Outcome.RETRY_SCHEDULED);
        assertThat(ledger.current.status()).isEqualTo(KnowledgeHypothesis.Status.QUEUED);
        assertThat(ledger.attempts).isEqualTo(1);
        assertThat(workflow.runOnce()).isEqualTo(VerifyKnowledgeHypothesis.Outcome.RESOLVED);
        assertThat(ledger.current.status()).isEqualTo(KnowledgeHypothesis.Status.VERIFIED);
    }

    private static final class FakeLedger implements KnowledgeHypothesisLedger {
        private KnowledgeHypothesis current;
        private int attempts;

        private FakeLedger(KnowledgeHypothesis current) {
            this.current = current;
        }

        @Override
        public AppendOutcome append(KnowledgeHypothesis value, UUID correlationId, UUID causationId) {
            current = value;
            return AppendOutcome.APPLIED;
        }

        @Override
        public Optional<KnowledgeHypothesis> find(UUID id) {
            return Optional.ofNullable(current);
        }

        @Override
        public Optional<Claim> claim(Instant now, Duration lease) {
            return current.status() == KnowledgeHypothesis.Status.QUEUED
                    ? Optional.of(new Claim(current, UUID.randomUUID(), attempts))
                    : Optional.empty();
        }

        @Override
        public AppendOutcome resolve(
                Claim claim,
                KnowledgeHypothesis.Status outcome,
                KnowledgeHypothesis.Verification provenance,
                Instant at,
                UUID correlationId) {
            current = current.resolve(outcome, provenance, at);
            return AppendOutcome.APPLIED;
        }

        @Override
        public void retry(Claim claim, String errorCode, Instant availableAt) {
            attempts++;
        }
    }
}
