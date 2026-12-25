package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AnalysisStoreMechanismPathNominatorTest {
    @Test
    void legReuseIdentityChangesWithEvidenceVersionsCandidateOrReviewContract() {
        var cause = new EventVersionKey(new UUID(0, 1), 2, 3);
        var effect = new EventVersionKey(new UUID(0, 2), 4, 5);
        var candidate = new UUID(0, 3);
        var runtime = "a".repeat(64);
        var baseline = AnalysisStoreMechanismPathNominator.legFingerprint(cause, effect, candidate, runtime);

        assertThat(AnalysisStoreMechanismPathNominator.legFingerprint(cause, effect, candidate, runtime))
                .isEqualTo(baseline);
        assertThat(AnalysisStoreMechanismPathNominator.legFingerprint(
                        new EventVersionKey(cause.eventId(), cause.factsVersion() + 1, cause.membershipVersion()),
                        effect,
                        candidate,
                        runtime))
                .isNotEqualTo(baseline);
        assertThat(AnalysisStoreMechanismPathNominator.legFingerprint(cause, effect, new UUID(0, 4), runtime))
                .isNotEqualTo(baseline);
        assertThat(AnalysisStoreMechanismPathNominator.legFingerprint(cause, effect, candidate, "b".repeat(64)))
                .isNotEqualTo(baseline);
    }
}
