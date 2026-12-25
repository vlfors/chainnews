package dev.vlfors.chainnews.events.internal.application.resolution.time;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.EvidenceReference;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventTimeNormalizerTest {

    private static final EvidenceReference EVIDENCE = new EvidenceReference(
            UUID.fromString("10000000-0000-0000-0000-000000000010"), "a".repeat(64), 0, 4, "time");

    private static final PublicationContext PUBLICATION =
            new PublicationContext(Instant.parse("2026-11-05T14:00:00Z"), "en");

    private final EventTimeNormalizer normalizer = new EventTimeNormalizer();

    @ParameterizedTest
    @MethodSource("exactTimes")
    void normalizesExactValuesToOneCanonicalUnit(
            TimeGranularity granularity, String value, String expectedStart, String expectedEndExclusive) {
        var result = normalizer.normalize(time(EventTimeKind.EXACT, granularity, value, null));

        assertThat(result.normalizationVersion()).isEqualTo(EventTimeNormalizer.VERSION);
        assertThat(result.bounded()).isTrue();
        assertThat(result.interval())
                .contains(new CanonicalTimeInterval(Instant.parse(expectedStart), Instant.parse(expectedEndExclusive)));
    }

    @ParameterizedTest
    @MethodSource("intervalTimes")
    void normalizesInclusiveSourceIntervalsToHalfOpenUtcIntervals(
            TimeGranularity granularity, String start, String end, String expectedStart, String expectedEndExclusive) {
        var result = normalizer.normalize(time(EventTimeKind.INTERVAL, granularity, start, end));

        assertThat(result.interval())
                .contains(new CanonicalTimeInterval(Instant.parse(expectedStart), Instant.parse(expectedEndExclusive)));
    }

    @Test
    void normalizesApproximateTimeOnlyWhenBothBoundsArePresent() {
        var bounded =
                normalizer.normalize(time(EventTimeKind.APPROXIMATE, TimeGranularity.MONTH, "2026-09", "2026-10"));
        var startOnly = normalizer.normalize(time(EventTimeKind.APPROXIMATE, TimeGranularity.MONTH, "2026-10", null));
        var noBounds = normalizer.normalize(time(EventTimeKind.APPROXIMATE, TimeGranularity.MONTH, null, null));

        assertThat(bounded.interval())
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-09-01T00:00:00Z"), Instant.parse("2026-11-01T00:00:00Z")));
        assertThat(startOnly.interval()).isEmpty();
        assertThat(noBounds.interval()).isEmpty();
    }

    @Test
    void keepsUnknownTimeExplicitlyUnbounded() {
        var result = normalizer.normalize(MentionedTime.unknown());

        assertThat(result.sourceKind()).isEqualTo(EventTimeKind.UNKNOWN);
        assertThat(result.sourceGranularity()).isEqualTo(TimeGranularity.UNKNOWN);
        assertThat(result.interval()).isEmpty();
    }

    @Test
    void keepsApproximateTimeWithUnknownGranularityUnbounded() {
        var result = normalizer.normalize(time(EventTimeKind.APPROXIMATE, TimeGranularity.UNKNOWN, null, null));

        assertThat(result.interval()).isEmpty();
    }

    @Test
    void rejectsInvalidFormatsInsteadOfGuessing() {
        var time = time(EventTimeKind.EXACT, TimeGranularity.DAY, "24-10-2026", null);

        assertThatThrownBy(() -> normalizer.normalize(time))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid DAY time value");
    }

    @Test
    void rejectsReversedIntervals() {
        var time = time(EventTimeKind.INTERVAL, TimeGranularity.DAY, "2026-10-25", "2026-10-24");

        assertThatThrownBy(() -> normalizer.normalize(time))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("startInclusive must be before endExclusive");
    }

    @Test
    void intervalOverlapUsesHalfOpenBoundarySemantics() {
        var first =
                new CanonicalTimeInterval(Instant.parse("2026-10-24T00:00:00Z"), Instant.parse("2026-10-25T00:00:00Z"));
        var adjacent =
                new CanonicalTimeInterval(Instant.parse("2026-10-25T00:00:00Z"), Instant.parse("2026-10-26T00:00:00Z"));
        var overlapping =
                new CanonicalTimeInterval(Instant.parse("2026-10-24T12:00:00Z"), Instant.parse("2026-10-25T12:00:00Z"));

        assertThat(first.overlaps(adjacent)).isFalse();
        assertThat(first.overlaps(overlapping)).isTrue();
        assertThat(overlapping.overlaps(first)).isTrue();
    }

    @Test
    void resolvesUnboundedApproximateRelativeExpressionFromPublication() {
        var result = normalizer.normalize(
                approximate("last week", TimeGranularity.UNKNOWN, null), EventModality.OCCURRED, PUBLICATION);

        assertThat(result.normalizationVersion()).isEqualTo(EventTimeNormalizer.VERSION);
        assertThat(result.sourceKind()).isEqualTo(EventTimeKind.APPROXIMATE);
        assertThat(result.sourceGranularity()).isEqualTo(TimeGranularity.DAY);
        assertThat(result.interval())
                .contains(new CanonicalTimeInterval(
                        Instant.parse("2026-10-25T00:00:00Z"), Instant.parse("2026-11-03T00:00:00Z")));
    }

    @Test
    void keepsModelNormalizedIntervalsUnchanged() {
        var modelTime = new MentionedTime(
                "last week",
                EventTimeKind.INTERVAL,
                TimeGranularity.DAY,
                "2026-10-26",
                "2026-11-01",
                evidence("last week"));

        var withPublication = normalizer.normalize(modelTime, EventModality.OCCURRED, PUBLICATION);

        assertThat(withPublication).isEqualTo(normalizer.normalize(modelTime));
    }

    @Test
    void leavesTimeUnboundedWithoutPublicationOrDictionaryMatch() {
        var relative = approximate("last week", TimeGranularity.UNKNOWN, null);
        var vague = approximate("recently", TimeGranularity.UNKNOWN, null);

        assertThat(normalizer.normalize(relative, EventModality.OCCURRED, null).bounded())
                .isFalse();
        assertThat(normalizer
                        .normalize(vague, EventModality.OCCURRED, PUBLICATION)
                        .bounded())
                .isFalse();
        assertThat(normalizer
                        .normalize(MentionedTime.unknown(), EventModality.OCCURRED, PUBLICATION)
                        .bounded())
                .isFalse();
    }

    @Test
    void comparesOnlyCompatibleNormalizationVersions() {
        assertThat(EventTimeNormalizer.comparable("event-time-normalization-v1", EventTimeNormalizer.VERSION))
                .isTrue();
        assertThat(EventTimeNormalizer.comparable("custom-v9", "custom-v9")).isTrue();
        assertThat(EventTimeNormalizer.comparable("event-time-normalization-v1", "event-time-normalization-v0"))
                .isFalse();
    }

    private static MentionedTime approximate(String expression, TimeGranularity granularity, String start) {
        return new MentionedTime(expression, EventTimeKind.APPROXIMATE, granularity, start, null, evidence(expression));
    }

    private static EvidenceReference evidence(String text) {
        return new EvidenceReference(
                UUID.fromString("10000000-0000-0000-0000-000000000010"), "a".repeat(64), 0, text.length(), text);
    }

    private static MentionedTime time(EventTimeKind kind, TimeGranularity granularity, String start, String end) {
        return new MentionedTime("time", kind, granularity, start, end, EVIDENCE);
    }

    private static Stream<Arguments> exactTimes() {
        return Stream.of(
                Arguments.of(
                        TimeGranularity.INSTANT,
                        "2026-10-24T08:30:00.000000999Z",
                        "2026-10-24T08:30:00Z",
                        "2026-10-24T08:30:00.000001Z"),
                Arguments.of(TimeGranularity.DAY, "2024-02-29", "2024-02-29T00:00:00Z", "2024-03-01T00:00:00Z"),
                Arguments.of(TimeGranularity.MONTH, "2025-12", "2025-12-01T00:00:00Z", "2026-01-01T00:00:00Z"),
                Arguments.of(TimeGranularity.YEAR, "2026", "2026-01-01T00:00:00Z", "2027-01-01T00:00:00Z"));
    }

    private static Stream<Arguments> intervalTimes() {
        return Stream.of(
                Arguments.of(
                        TimeGranularity.INSTANT,
                        "2026-10-24T08:30:00Z",
                        "2026-10-24T08:30:01Z",
                        "2026-10-24T08:30:00Z",
                        "2026-10-24T08:30:01.000001Z"),
                Arguments.of(
                        TimeGranularity.DAY,
                        "2024-02-28",
                        "2024-02-29",
                        "2024-02-28T00:00:00Z",
                        "2024-03-01T00:00:00Z"),
                Arguments.of(
                        TimeGranularity.MONTH, "2025-12", "2026-01", "2025-12-01T00:00:00Z", "2026-02-01T00:00:00Z"),
                Arguments.of(TimeGranularity.YEAR, "2025", "2026", "2025-01-01T00:00:00Z", "2027-01-01T00:00:00Z"));
    }
}
