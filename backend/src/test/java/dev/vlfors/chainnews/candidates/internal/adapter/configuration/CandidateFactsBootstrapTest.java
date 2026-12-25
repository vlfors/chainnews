package dev.vlfors.chainnews.candidates.internal.adapter.configuration;

import dev.vlfors.chainnews.candidates.internal.adapter.messaging.CandidateEventFactsMapper;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateEventFactsStore;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import dev.vlfors.chainnews.events.candidatefacts.CandidateEventType;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFacts;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsBootstrapReader;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsChanged;
import dev.vlfors.chainnews.events.candidatefacts.CanonicalEventFactsPage;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CandidateFactsBootstrapTest {
    /** REL-46: schema v2 messages and history rows written before {@code timeBasis} existed read as STATED. */
    @Test
    void factsWithoutTimeBasisReadAsStatedAndMapThrough() {
        var json = JsonMapper.builder().build();
        var historicalFacts = """
                {"eventId":"00000000-0000-0000-0000-000000000077","eventFactsVersion":1,"membershipVersion":1,
                 "snapshotVersion":1,"eventType":"ACQUISITION","timeStart":null,"timeEndExclusive":null,
                 "timeGranularity":"UNKNOWN","lifecycleStatus":"OCCURRED","consistencyStatus":"CONSISTENT",
                 "identityStatus":"PROVISIONAL","entities":[]}
                """;
        var old = json.readValue(historicalFacts, CanonicalEventFacts.class);
        assertThat(old.timeBasis()).isEqualTo(CanonicalEventFacts.TimeBasis.STATED);

        var historicalMessage = json.readValue("""
                {"messageId":"00000000-0000-0000-0000-000000000001","facts":%s,
                 "correlationId":"00000000-0000-0000-0000-000000000002",
                 "causationId":"00000000-0000-0000-0000-000000000003",
                 "occurredAt":"2026-11-03T00:00:00Z","schemaVersion":2}
                """.formatted(historicalFacts), CanonicalEventFactsChanged.class);
        assertThat(historicalMessage.facts()).isEqualTo(old);

        var fallback = new CanonicalEventFacts(
                old.eventId(),
                1,
                1,
                1,
                old.eventType(),
                Instant.parse("2026-11-03T00:00:00Z"),
                Instant.parse("2026-11-10T00:00:00Z"),
                CanonicalEventFacts.TimeGranularity.DAY,
                old.lifecycleStatus(),
                old.consistencyStatus(),
                old.identityStatus(),
                List.of(),
                CanonicalEventFacts.TimeBasis.PUBLICATION_FALLBACK);
        var roundTrip = json.readValue(json.writeValueAsString(fallback), CanonicalEventFacts.class);
        assertThat(roundTrip).isEqualTo(fallback);
        assertThat(CandidateEventFactsMapper.map(roundTrip).publicationFallbackTime())
                .isTrue();
    }

    @Test
    void auditVersionChangeGetsANewInboxIdentity() {
        var initial = facts(1, 1);
        var auditChanged = facts(2, 2);

        assertThat(CandidateFactsBootstrap.messageId(initial))
                .isNotEqualTo(CandidateFactsBootstrap.messageId(auditChanged));
    }

    @Test
    void contractErrorOfOneHistoricalEventDoesNotStopTheBootstrap() {
        var broken = facts(new UUID(0, 78), 1, 1);
        var healthy = facts(new UUID(0, 79), 1, 1);
        var reader = mock(CanonicalEventFactsBootstrapReader.class);
        var store = mock(CandidateEventFactsStore.class);
        var telemetry = mock(CandidateSearchTelemetry.class);
        when(reader.readAfter(null, 250)).thenReturn(new CanonicalEventFactsPage(List.of(broken, healthy), null));
        when(store.apply(eq(CandidateFactsBootstrap.messageId(broken)), any()))
                .thenThrow(new IllegalArgumentException("same eventFactsVersion has different facts"));
        var bootstrap = new CandidateFactsBootstrap(
                reader,
                store,
                new CandidateSearchProperties(
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                telemetry);

        bootstrap.run(new DefaultApplicationArguments(new String[0]));

        verify(store)
                .apply(
                        eq(CandidateFactsBootstrap.messageId(healthy)),
                        argThat(facts -> facts.eventId().equals(healthy.eventId())));
        verify(telemetry).deadLetter();
    }

    private static CanonicalEventFacts facts(long membershipVersion, long snapshotVersion) {
        return facts(new UUID(0, 77), membershipVersion, snapshotVersion);
    }

    private static CanonicalEventFacts facts(UUID eventId, long membershipVersion, long snapshotVersion) {
        return new CanonicalEventFacts(
                eventId,
                1,
                membershipVersion,
                snapshotVersion,
                CandidateEventType.MARKET_MOVEMENT,
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-01-02T00:00:00Z"),
                CanonicalEventFacts.TimeGranularity.DAY,
                CanonicalEventFacts.LifecycleStatus.OCCURRED,
                CanonicalEventFacts.ConsistencyStatus.CONSISTENT,
                CanonicalEventFacts.IdentityStatus.CONFIRMED,
                List.of());
    }
}
