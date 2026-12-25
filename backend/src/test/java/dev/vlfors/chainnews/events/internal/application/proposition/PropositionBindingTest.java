package dev.vlfors.chainnews.events.internal.application.proposition;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PropositionBindingTest {

    private static final UUID PROPOSITION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID CAUSE_EVENT = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID EFFECT_EVENT = UUID.fromString("00000000-0000-0000-0000-000000000202");

    @Test
    void bindingProgressesWithoutInventingAnEventEndpoint() {
        assertThat(decide(unassigned("cause"), unassigned("effect"), false).state())
                .isEqualTo(PropositionBinding.State.PENDING);
        assertThat(decide(assigned(CAUSE_EVENT, 1, "cause"), unassigned("effect"), false)
                        .state())
                .isEqualTo(PropositionBinding.State.PARTIAL);
        assertThat(decide(assigned(CAUSE_EVENT, 1, "cause"), assigned(EFFECT_EVENT, 2, "effect"), false))
                .satisfies(binding -> {
                    assertThat(binding.state()).isEqualTo(PropositionBinding.State.BOUND);
                    assertThat(binding.causeEventId()).contains(CAUSE_EVENT);
                    assertThat(binding.effectEventId()).contains(EFFECT_EVENT);
                });
    }

    @Test
    void aSelfPairIsConflictedAndSupersessionWinsOverAllOtherStates() {
        var selfPair = decide(assigned(CAUSE_EVENT, 3, "cause"), assigned(CAUSE_EVENT, 4, "effect"), false);
        var superseded = decide(assigned(CAUSE_EVENT, 3, "cause"), unassigned("effect"), true);

        assertThat(selfPair.state()).isEqualTo(PropositionBinding.State.CONFLICTED);
        assertThat(selfPair.reasonCode()).isEqualTo("SELF_PAIR_BINDING");
        assertThat(superseded.state()).isEqualTo(PropositionBinding.State.SUPERSEDED);
    }

    @Test
    void aMateriallyIdenticalDecisionHasAStableFingerprint() {
        var first = decide(assigned(CAUSE_EVENT, 7, "cause"), assigned(EFFECT_EVENT, 8, "effect"), false);
        var replay = decide(assigned(CAUSE_EVENT, 7, "cause"), assigned(EFFECT_EVENT, 8, "effect"), false);

        assertThat(replay.fingerprint()).isEqualTo(first.fingerprint()).hasSize(64);
    }

    private static PropositionBinding.Decision decide(
            PropositionBinding.Side cause, PropositionBinding.Side effect, boolean superseded) {
        return PropositionBinding.decide(PROPOSITION, cause, effect, superseded);
    }

    private static PropositionBinding.Side unassigned(String fingerprint) {
        return new PropositionBinding.Side(Optional.empty(), Optional.empty(), fingerprint);
    }

    private static PropositionBinding.Side assigned(UUID eventId, long version, String fingerprint) {
        return new PropositionBinding.Side(Optional.of(eventId), Optional.of(version), fingerprint);
    }
}
