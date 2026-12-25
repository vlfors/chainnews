package dev.vlfors.chainnews.causality.internal.application.temporal;

import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.EventTime.Granularity;
import dev.vlfors.chainnews.causality.internal.domain.EventTime.Lifecycle;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment.Plausibility;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment.Relation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class TemporalRelationAnalyzerTest {
    private final TemporalRelationAnalyzer analyzer = new TemporalRelationAnalyzer("causal-temporal-v1");

    @Test
    void halfOpenEndpointTouchingTargetStartIsBefore() {
        var result = analyzer.assess(day("2026-03-01", Lifecycle.OCCURRED), day("2026-03-02", Lifecycle.OCCURRED));
        assertThat(result.relation()).isEqualTo(Relation.BEFORE);
        assertThat(result.plausibility()).isEqualTo(Plausibility.COMPATIBLE);
        assertThat(result.gapSeconds()).isZero();
    }

    @Test
    void coarseRangesThatIntersectStayIndeterminate() {
        assertThat(analyzer.assess(month("2026-03"), day("2026-03-15", Lifecycle.OCCURRED))
                        .relation())
                .isEqualTo(Relation.INDETERMINATE);
        var dayInsideMonth = analyzer.assess(day("2026-03-02", Lifecycle.OCCURRED), month("2026-03"));
        assertThat(dayInsideMonth.relation()).isEqualTo(Relation.INDETERMINATE);
        assertThat(dayInsideMonth.plausibility()).isEqualTo(Plausibility.INDETERMINATE);
    }

    @Test
    void sourceProvablyStartingAfterEveryTargetStartIsIncompatible() {
        var result = analyzer.assess(day("2026-04-01", Lifecycle.OCCURRED), month("2026-03"));
        assertThat(result.relation()).isEqualTo(Relation.AFTER);
        assertThat(result.plausibility()).isEqualTo(Plausibility.INCOMPATIBLE);
        assertThat(analyzer.assess(year(2027), day("2026-12-31", Lifecycle.OCCURRED))
                        .relation())
                .isEqualTo(Relation.AFTER);
    }

    @Test
    void equalInstantsAreSameStartAndNotCompatible() {
        var at = Instant.parse("2026-03-01T10:00:00Z");
        var instant = new EventTime(at, at.plusSeconds(1), Granularity.INSTANT, Lifecycle.OCCURRED);
        var result = analyzer.assess(instant, instant);
        assertThat(result.relation()).isEqualTo(Relation.SAME_START);
        assertThat(result.plausibility()).isEqualTo(Plausibility.INDETERMINATE);
    }

    @Test
    void ongoingSourceWithoutBoundaryOnlyStartedBefore() {
        var ongoing = new EventTime(Instant.parse("2026-02-01T00:00:00Z"), null, Granularity.DAY, Lifecycle.ONGOING);
        var result = analyzer.assess(ongoing, day("2026-03-02", Lifecycle.OCCURRED));
        assertThat(result.relation()).isEqualTo(Relation.STARTED_BEFORE);
        assertThat(result.plausibility()).isEqualTo(Plausibility.COMPATIBLE);

        var observed = new EventTime(
                Instant.parse("2026-02-01T00:00:00Z"),
                Instant.parse("2026-04-01T00:00:00Z"),
                Granularity.DAY,
                Lifecycle.ONGOING);
        assertThat(analyzer.assess(observed, day("2026-03-02", Lifecycle.OCCURRED))
                        .relation())
                .isEqualTo(Relation.OVERLAPS);
    }

    @Test
    void ongoingObservationBoundaryIsNeverTreatedAsAnEnd() {
        // The boundary before the target does not make an ONGOING source BEFORE the target.
        var ongoing = new EventTime(
                Instant.parse("2026-02-01T00:00:00Z"),
                Instant.parse("2026-02-10T00:00:00Z"),
                Granularity.DAY,
                Lifecycle.ONGOING);
        assertThat(analyzer.assess(ongoing, day("2026-03-02", Lifecycle.OCCURRED))
                        .relation())
                .isEqualTo(Relation.STARTED_BEFORE);
    }

    @Test
    void unknownGranularityOrMissingStartIsIndeterminate() {
        var unknown =
                new EventTime(Instant.parse("2026-02-01T00:00:00Z"), null, Granularity.UNKNOWN, Lifecycle.OCCURRED);
        assertThat(analyzer.assess(unknown, day("2026-03-02", Lifecycle.OCCURRED))
                        .reasonCodes())
                .containsExactly("UNKNOWN_TIME");
        var missing = new EventTime(null, null, Granularity.DAY, Lifecycle.OCCURRED);
        assertThat(analyzer.assess(day("2026-03-01", Lifecycle.OCCURRED), missing)
                        .relation())
                .isEqualTo(Relation.INDETERMINATE);
    }

    @Test
    void offsetsAreNormalizedToUtcBoundaries() {
        // 2026-03-01T23:30-02:00 is 2026-03-02T01:30Z, i.e. inside the target UTC day.
        var start = OffsetDateTime.parse("2026-03-01T23:30:00-02:00").toInstant();
        var instant = new EventTime(start, start.plusSeconds(1), Granularity.INSTANT, Lifecycle.OCCURRED);
        assertThat(analyzer.assess(instant, day("2026-03-02", Lifecycle.OCCURRED))
                        .relation())
                .isEqualTo(Relation.INDETERMINATE);
    }

    private static EventTime day(String date, Lifecycle lifecycle) {
        var start = Instant.parse(date + "T00:00:00Z");
        return new EventTime(start, start.plusSeconds(86_400), Granularity.DAY, lifecycle);
    }

    private static EventTime month(String month) {
        var start = OffsetDateTime.parse(month + "-01T00:00:00Z");
        return new EventTime(start.toInstant(), start.plusMonths(1).toInstant(), Granularity.MONTH, Lifecycle.OCCURRED);
    }

    private static EventTime year(int year) {
        var start = OffsetDateTime.parse(year + "-01-01T00:00:00Z");
        return new EventTime(start.toInstant(), start.plusYears(1).toInstant(), Granularity.YEAR, Lifecycle.OCCURRED);
    }
}
