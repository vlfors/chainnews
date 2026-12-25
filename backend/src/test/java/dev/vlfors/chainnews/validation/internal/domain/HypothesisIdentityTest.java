package dev.vlfors.chainnews.validation.internal.domain;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HypothesisIdentityTest {
    @RepeatedTest(50)
    void idIsAStableFunctionOfTheDirectedIdentity() {
        var source = UUID.randomUUID();
        var target = UUID.randomUUID();
        var identity = HypothesisIdentity.influence(source, target);

        assertThat(HypothesisIdentity.influence(source, target).hypothesisId()).isEqualTo(identity.hypothesisId());
        assertThat(HypothesisIdentity.influence(target, source).hypothesisId()).isNotEqualTo(identity.hypothesisId());
        assertThat(identity.hypothesisId().version()).isEqualTo(5);
    }

    @Test
    void sourceMustDifferFromTarget() {
        var event = UUID.randomUUID();
        assertThatThrownBy(() -> HypothesisIdentity.influence(event, event))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hypothesisRejectsAnIdThatIsNotItsIdentity() {
        var identity = HypothesisIdentity.influence(UUID.randomUUID(), UUID.randomUUID());
        assertThatThrownBy(() -> new RelationHypothesis(
                        UUID.randomUUID(),
                        identity,
                        HypothesisStatus.ACTIVE,
                        1,
                        null,
                        0,
                        0,
                        Instant.now(),
                        Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void discoveryFingerprintCoversTheFullCandidateEvaluationIdentity() {
        var hypothesisId = UUID.randomUUID();
        var evaluation = ValidationFingerprint.sha256("e");
        var first = new CandidateDiscovery(UUID.randomUUID(), 1, evaluation, UUID.randomUUID(), 1);
        var nextRun = new CandidateDiscovery(first.candidateId(), 1, evaluation, UUID.randomUUID(), 2);

        assertThat(first.fingerprint(hypothesisId))
                .isEqualTo(first.fingerprint(hypothesisId))
                .isNotEqualTo(nextRun.fingerprint(hypothesisId));
    }
}
