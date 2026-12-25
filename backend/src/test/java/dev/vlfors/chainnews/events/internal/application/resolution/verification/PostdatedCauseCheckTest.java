package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import dev.vlfors.chainnews.events.internal.application.resolution.time.CanonicalTimeInterval;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PostdatedCauseCheckTest {

    private static final UUID SEC = new UUID(0, 1);
    private static final UUID BINANCE = new UUID(0, 2);
    private static final UUID OTHER = new UUID(0, 3);

    /** "Solana fell on Oct 23 because the SEC sued Binance" while the reported lawsuit is on Oct 27. */
    private final CanonicalEventSnapshot restatedLawsuit =
            lawsuit(10, "2026-10-16T00:00:00Z", "2026-10-24T00:00:00Z", Set.of(SEC, BINANCE), Set.of());

    private final CanonicalEventSnapshot reportedLawsuit =
            lawsuit(11, "2026-10-27T00:00:00Z", "2026-10-28T00:00:00Z", Set.of(SEC, BINANCE), Set.of());

    @Test
    void selfSourcedCauseContradictedByALaterReportIsDeferred() {
        assertThat(PostdatedCauseCheck.deferralReason(restatedLawsuit, true, List.of(restatedLawsuit, reportedLawsuit)))
                .contains(PostdatedCauseCheck.CAUSE_POSTDATES_CLAIM);
    }

    @Test
    void independentlyReportedCauseOrNoContradictingReportIsKept() {
        assertThat(PostdatedCauseCheck.deferralReason(restatedLawsuit, false, List.of(reportedLawsuit)))
                .as("cause also reported by another article")
                .isEmpty();
        assertThat(PostdatedCauseCheck.deferralReason(restatedLawsuit, true, List.of(restatedLawsuit)))
                .as("cause known only from the effect article, nothing contradicts it")
                .isEmpty();
    }

    @Test
    void earlierFarAwayUnrelatedOrProvisionalOnlyReportsDoNotDefer() {
        var earlier = lawsuit(12, "2026-10-10T00:00:00Z", "2026-10-11T00:00:00Z", Set.of(SEC, BINANCE), Set.of());
        var muchLater = lawsuit(13, "2026-11-05T00:00:00Z", "2026-11-06T00:00:00Z", Set.of(SEC, BINANCE), Set.of());
        var otherParties = lawsuit(14, "2026-10-27T00:00:00Z", "2026-10-28T00:00:00Z", Set.of(OTHER), Set.of());
        var provisionalShared =
                lawsuit(15, "2026-10-27T00:00:00Z", "2026-10-28T00:00:00Z", Set.of(SEC, BINANCE), Set.of(SEC, BINANCE));

        assertThat(PostdatedCauseCheck.deferralReason(
                        restatedLawsuit, true, List.of(earlier, muchLater, otherParties, provisionalShared)))
                .isEmpty();
    }

    private static CanonicalEventSnapshot lawsuit(
            long id, String start, String end, Set<UUID> parties, Set<UUID> provisional) {
        var participants = Map.<EventArgumentRole, Set<UUID>>of(EventArgumentRole.PLAINTIFF, parties);
        return new CanonicalEventSnapshot(
                new UUID(1, id),
                EventType.LEGAL_PROCEEDING,
                new NormalizedEventTime(
                        EventTimeKind.INTERVAL,
                        TimeGranularity.DAY,
                        Optional.of(new CanonicalTimeInterval(Instant.parse(start), Instant.parse(end))),
                        "event-time-normalization-v2"),
                new ConfirmedIdentityFacts("entity-resolution-v3", participants, Set.of(), provisional),
                1,
                EventConsistencyStatus.CONSISTENT,
                EventLifecycleStatus.OCCURRED);
    }
}
