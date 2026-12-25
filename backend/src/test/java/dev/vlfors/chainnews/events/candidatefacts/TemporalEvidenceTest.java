package dev.vlfors.chainnews.events.candidatefacts;

import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class TemporalEvidenceTest {
    @Test
    void legacyStatedFingerprintDoesNotGainATemporalSuffix() {
        assertThat(TemporalEvidence.legacy(CanonicalEventFacts.TimeBasis.STATED).fingerprintSuffix())
                .isEmpty();
        assertThat(TemporalEvidence.legacy(CanonicalEventFacts.TimeBasis.PUBLICATION_FALLBACK)
                        .fingerprintSuffix())
                .isEmpty();
    }

    @Test
    void changingTemporalProvenanceChangesTheFactsSuffixAndThePairFingerprint() {
        var first = TemporalEvidence.unknown("no-time");
        var revised = TemporalEvidence.statedInterval("stated-interval", Instant.parse("2026-10-01T00:00:00Z"));

        assertThat(first.fingerprintSuffix()).isNotEqualTo(revised.fingerprintSuffix());
        assertThat(AnalysisResult.pairFingerprint(
                        "eval", "facts" + first.fingerprintSuffix(), "e", "t", "te", "temporal", "1", "analyzer"))
                .isNotEqualTo(AnalysisResult.pairFingerprint(
                        "eval", "facts" + revised.fingerprintSuffix(), "e", "t", "te", "temporal", "1", "analyzer"));
    }

    @Test
    void observationTimeIsNotStatedEventTimeAndDoesNotOrderEvents() {
        var earlier = TemporalEvidence.observation(Instant.parse("2026-10-01T00:00:00Z"), "first-publication");
        var later = TemporalEvidence.observation(Instant.parse("2026-10-08T00:00:00Z"), "first-publication");

        assertThat(earlier.statedInterval()).isFalse();
        assertThat(TemporalEvidence.ordersByObservation(earlier, later)).isFalse();
    }

    @Test
    void relativeOrderCarriesTheStatementWithoutAnObservationInstant() {
        var relative = TemporalEvidence.relative("after the lawsuit", "mention-expression");

        assertThat(relative.observationTime()).isNull();
        assertThat(relative.relativeOrder()).isEqualTo("after the lawsuit");
        assertThat(relative.statedInterval()).isFalse();
    }
}
