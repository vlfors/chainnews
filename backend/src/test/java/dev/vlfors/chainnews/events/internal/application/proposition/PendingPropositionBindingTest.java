package dev.vlfors.chainnews.events.internal.application.proposition;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PendingPropositionBindingTest {
    @Test
    void unresolvedCauseStaysBoundedAndDoesNotBecomeCanonicalBrent() {
        var proposition = UUID.randomUUID();
        var mention = UUID.randomUUID();
        var bitcoin = UUID.randomUUID();
        var brent = UUID.randomUUID();
        var wti = UUID.randomUUID();
        var oil = UUID.randomUUID();
        var extra = UUID.randomUUID();
        var decision = PendingPropositionBinding.decide(
                        proposition,
                        new PendingPropositionBinding.Side(mention, null),
                        new PendingPropositionBinding.Side(UUID.randomUUID(), bitcoin),
                        List.of(brent, wti, oil, extra, bitcoin))
                .orElseThrow();

        assertThat(decision.status()).isEqualTo(PendingPropositionBinding.PENDING_CAUSE);
        assertThat(decision.unresolvedMentionId()).isEqualTo(mention);
        assertThat(decision.admissibleEventIds()).containsExactly(brent, wti, oil);
        assertThat(decision.admissibleEventIds()).doesNotContain(bitcoin, extra);
        assertThat(decision.activatesRelation()).isFalse();
        assertThat(PendingPropositionBinding.decide(
                                proposition,
                                new PendingPropositionBinding.Side(mention, null),
                                new PendingPropositionBinding.Side(UUID.randomUUID(), bitcoin),
                                List.of(brent, wti, oil))
                        .orElseThrow()
                        .fingerprint())
                .isEqualTo(decision.fingerprint());
    }

    @Test
    void resolvingTheMentionRetiresThePendingBindingOnce() {
        var proposition = UUID.randomUUID();
        var pending = PendingPropositionBinding.decide(
                        proposition,
                        new PendingPropositionBinding.Side(UUID.randomUUID(), null),
                        new PendingPropositionBinding.Side(UUID.randomUUID(), UUID.randomUUID()),
                        List.of(UUID.randomUUID()))
                .orElseThrow();
        var resolved = UUID.randomUUID();
        var first = PendingPropositionBinding.resolve(pending, resolved, null);
        var again = PendingPropositionBinding.resolve(pending, resolved, first.canonicalFingerprint());

        assertThat(first.status()).isEqualTo(PendingPropositionBinding.RETIRED);
        assertThat(first.reanalyse()).isTrue();
        assertThat(again.reanalyse()).isFalse();
        assertThat(PendingPropositionBinding.decide(
                        proposition,
                        new PendingPropositionBinding.Side(UUID.randomUUID(), UUID.randomUUID()),
                        new PendingPropositionBinding.Side(UUID.randomUUID(), UUID.randomUUID()),
                        List.of()))
                .isEmpty();
    }
}
