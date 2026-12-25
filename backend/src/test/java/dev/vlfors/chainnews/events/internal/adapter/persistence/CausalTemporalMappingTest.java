package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.candidatefacts.CandidateEventType;
import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CausalTemporalMappingTest {
    @Test
    void observationTimeIsNotCopiedIntoTheEventInterval() {
        var observed = Instant.parse("2026-10-01T00:00:00Z");
        var causal = JdbcCausalAnalysisContextReader.map(
                facts(null, null, TemporalEvidence.observation(observed, "first-publication")), "fingerprint");

        assertThat(causal.timeStart()).isNull();
        assertThat(causal.timeEndExclusive()).isNull();
        assertThat(causal.observationTime()).isEqualTo(observed);
        assertThat(causal.temporalKind()).isEqualTo("OBSERVATION_TIME");
    }

    @Test
    void relativeOrderIsPassedWithoutAPreciseDate() {
        var causal = JdbcCausalAnalysisContextReader.map(
                facts(null, null, TemporalEvidence.relative("after the lawsuit", "mention-expression")), "fingerprint");

        assertThat(causal.timeStart()).isNull();
        assertThat(causal.relativeOrder()).isEqualTo("after the lawsuit");
        assertThat(causal.temporalKind()).isEqualTo("RELATIVE_ORDER");
    }

    @Test
    void publicationFallbackStaysHiddenFromCausalityAsEventTime() {
        var facts = new CanonicalEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                Instant.parse("2026-10-01T00:00:00Z"),
                Instant.parse("2026-10-08T00:00:00Z"),
                CanonicalEventFacts.TimeGranularity.DAY,
                CanonicalEventFacts.LifecycleStatus.OCCURRED,
                CanonicalEventFacts.ConsistencyStatus.CONSISTENT,
                CanonicalEventFacts.IdentityStatus.CONFIRMED,
                List.of(),
                CanonicalEventFacts.TimeBasis.PUBLICATION_FALLBACK);
        var causal = JdbcCausalAnalysisContextReader.map(facts, "fingerprint");

        assertThat(causal.timeStart()).isNull();
        assertThat(causal.temporalKind()).isNull();
    }

    private static CanonicalEventFacts facts(Instant start, Instant end, TemporalEvidence temporal) {
        return new CanonicalEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                start,
                end,
                CanonicalEventFacts.TimeGranularity.UNKNOWN,
                CanonicalEventFacts.LifecycleStatus.OCCURRED,
                CanonicalEventFacts.ConsistencyStatus.CONSISTENT,
                CanonicalEventFacts.IdentityStatus.PROVISIONAL,
                List.of(),
                CanonicalEventFacts.TimeBasis.STATED,
                temporal);
    }
}
