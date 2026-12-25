package dev.vlfors.chainnews.candidates.targetsets;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CandidateTargetSetTest {
    private static final CandidatePairSignals SIGNALS = new CandidatePairSignals(0.5, 0.5, 0.5, 0.5, 1, 10, List.of());

    @Test
    void selectedSetFingerprintIgnoresCandidateAndLifecycleIdentity() {
        var source = new UUID(0, 2);
        var first = List.of(pair(new UUID(0, 1), source, 1));
        var reselected = List.of(pair(new UUID(0, 9), source, 3));

        assertThat(CandidateTargetSet.selectedSetFingerprint(1, 1, first))
                .isEqualTo(CandidateTargetSet.selectedSetFingerprint(1, 1, reselected))
                .isNotEqualTo(CandidateTargetSet.selectedSetFingerprint(2, 1, first));
    }

    @Test
    void manifestRejectsCountOrFingerprintThatDoesNotMatchPairs() {
        var pairs = List.of(pair(new UUID(0, 1), new UUID(0, 2), 1));
        var fingerprint = CandidateTargetSet.selectedSetFingerprint(1, 1, pairs);

        assertThatThrownBy(() -> manifest(pairs, 2, fingerprint)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> manifest(pairs, 1, "0".repeat(64))).isInstanceOf(IllegalArgumentException.class);
        assertThat(manifest(pairs, 1, fingerprint).pairs()).hasSize(1);
    }

    @Test
    void materialFingerprintIgnoresRankButChangesWithFacts() {
        var source = new UUID(0, 2);
        var first = pair(new UUID(0, 1), source, 1);
        var reranked = new CandidateTargetSetPair(
                first.candidateId(),
                source,
                first.lifecycleVersion(),
                first.evaluationFingerprint(),
                9,
                first.sourceEventFactsVersion(),
                first.sourceMembershipVersion(),
                first.sourceSnapshotVersion(),
                first.sourceFactsFingerprint(),
                first.signals(),
                first.origin(),
                first.channels());
        var changedFacts = new CandidateTargetSetPair(
                first.candidateId(),
                source,
                first.lifecycleVersion(),
                first.evaluationFingerprint(),
                1,
                2,
                first.sourceMembershipVersion(),
                first.sourceSnapshotVersion(),
                "a".repeat(64),
                first.signals(),
                first.origin(),
                first.channels());
        var firstManifest =
                manifest(List.of(first), 1, CandidateTargetSet.selectedSetFingerprint(1, 1, List.of(first)));

        assertThat(firstManifest.materialFingerprint(first)).isEqualTo(firstManifest.materialFingerprint(reranked));
        assertThat(firstManifest.materialFingerprint(first))
                .isNotEqualTo(firstManifest.materialFingerprint(changedFacts));
    }

    private static CandidateTargetSet manifest(List<CandidateTargetSetPair> pairs, int count, String fingerprint) {
        return new CandidateTargetSet(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                new UUID(0, 3),
                1,
                1,
                1,
                "search-v1",
                1,
                "c".repeat(64),
                pairs,
                count,
                fingerprint,
                UUID.randomUUID(),
                UUID.randomUUID(),
                1);
    }

    private static CandidateTargetSetPair pair(UUID candidateId, UUID source, long lifecycle) {
        return new CandidateTargetSetPair(
                candidateId, source, lifecycle, "e".repeat(64), 1, 1, 1, 1, "f".repeat(64), SIGNALS);
    }
}
