package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventType;
import dev.vlfors.chainnews.events.candidatefacts.TemporalEvidence;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UnknownTimeSourcesTest {
    @Test
    void anUndatedSourceIsAdmittedUnderItsOwnQuota() {
        var undated = unknown();
        var selected = UnknownTimeSources.select(List.of(undated), Set.of(), 1);

        assertThat(selected).containsExactly(undated);
    }

    @Test
    void aZeroQuotaAdmitsNothing() {
        assertThat(UnknownTimeSources.select(List.of(unknown()), Set.of(), 0)).isEmpty();
    }

    @Test
    void aDifferentProvenanceChangesTheCandidateFingerprint() {
        var unknown = facts(TemporalEvidence.unknown("no-time"));
        var stated = facts(TemporalEvidence.statedInterval("stated-interval", null));

        assertThat(unknown.fingerprint()).isNotEqualTo(stated.fingerprint());
        assertThat(unknown.unknownTimeEvidence()).isTrue();
        assertThat(stated.unknownTimeEvidence()).isFalse();
    }

    private static CandidateEventFacts unknown() {
        return facts(TemporalEvidence.unknown("no-time"));
    }

    private static CandidateEventFacts facts(TemporalEvidence temporal) {
        return new CandidateEventFacts(
                UUID.randomUUID(),
                1,
                1,
                1,
                CandidateEventType.MARKET_MOVEMENT,
                null,
                null,
                CandidateEventFacts.TimeGranularity.UNKNOWN,
                CandidateEventFacts.LifecycleStatus.OCCURRED,
                CandidateEventFacts.ConsistencyStatus.CONSISTENT,
                CandidateEventFacts.IdentityStatus.CONFIRMED,
                List.of(),
                CandidateEventFacts.TimeBasis.STATED,
                temporal);
    }
}
