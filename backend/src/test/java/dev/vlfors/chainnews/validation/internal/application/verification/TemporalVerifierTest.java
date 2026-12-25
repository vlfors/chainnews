package dev.vlfors.chainnews.validation.internal.application.verification;

import dev.vlfors.chainnews.validation.internal.application.verification.TemporalVerifier.Granularity;
import dev.vlfors.chainnews.validation.internal.application.verification.TemporalVerifier.Lifecycle;
import dev.vlfors.chainnews.validation.internal.application.verification.TemporalVerifier.Operand;
import dev.vlfors.chainnews.validation.internal.application.verification.TemporalVerifier.Plausibility;
import dev.vlfors.chainnews.validation.internal.application.verification.TemporalVerifier.Relation;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TemporalVerifierTest {
    private final TemporalVerifier verifier = new TemporalVerifier();

    @Test
    void occurredSourceEndingBeforeTheTargetIsBefore() {
        assertThat(verifier.compute(day("2026-01-10", Lifecycle.OCCURRED), day("2026-01-12", Lifecycle.OCCURRED)))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.BEFORE, Plausibility.COMPATIBLE, 86_400L, List.of("SOURCE_ENDS_BEFORE_TARGET")));
    }

    @Test
    void ongoingSourceCoveringTheTargetStartOverlaps() {
        var ongoing = new Operand(at("2026-01-10"), at("2026-03-01"), Granularity.DAY, Lifecycle.ONGOING);
        assertThat(verifier.compute(ongoing, day("2026-02-01", Lifecycle.OCCURRED)))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.OVERLAPS,
                        Plausibility.COMPATIBLE,
                        1_814_400L,
                        List.of("ONGOING_COVERS_TARGET_START")));
    }

    @Test
    void ongoingSourceObservedOnlyBeforeTheTargetStartedBefore() {
        var ongoing = new Operand(at("2026-01-10"), at("2026-01-20"), Granularity.DAY, Lifecycle.ONGOING);
        assertThat(verifier.compute(ongoing, day("2026-02-01", Lifecycle.OCCURRED)))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.STARTED_BEFORE,
                        Plausibility.COMPATIBLE,
                        1_814_400L,
                        List.of("ONGOING_STARTED_BEFORE_TARGET")));
    }

    @Test
    void identicalInstantsAreSameStartAndIndeterminate() {
        var instant = new Operand(Instant.parse("2026-01-10T10:00:00Z"), null, Granularity.INSTANT, Lifecycle.OCCURRED);
        assertThat(verifier.compute(instant, instant))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.SAME_START, Plausibility.INDETERMINATE, 0L, List.of("SAME_INSTANT")));
    }

    @Test
    void sourceStartingAfterEveryTargetStartIsAfterAndIncompatible() {
        assertThat(verifier.compute(day("2026-02-10", Lifecycle.OCCURRED), day("2026-01-10", Lifecycle.OCCURRED)))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.AFTER, Plausibility.INCOMPATIBLE, null, List.of("SOURCE_STARTS_AFTER_TARGET")));
    }

    @Test
    void overlappingCoarseRangesAndUnknownTimesAreIndeterminate() {
        var month = new Operand(at("2026-01-01"), at("2026-02-01"), Granularity.MONTH, Lifecycle.OCCURRED);
        assertThat(verifier.compute(month, day("2026-01-15", Lifecycle.OCCURRED)))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.INDETERMINATE, Plausibility.INDETERMINATE, null, List.of("OVERLAPPING_RANGES")));
        var unknown = new Operand(null, null, Granularity.UNKNOWN, Lifecycle.UNKNOWN);
        assertThat(verifier.compute(unknown, day("2026-01-15", Lifecycle.OCCURRED)))
                .isEqualTo(new TemporalVerifier.Computed(
                        Relation.INDETERMINATE, Plausibility.INDETERMINATE, null, List.of("UNKNOWN_TIME")));
        var year = new Operand(at("2025-01-01"), at("2026-01-01"), Granularity.YEAR, Lifecycle.OCCURRED);
        assertThat(verifier.compute(year, day("2026-01-15", Lifecycle.OCCURRED)).relation())
                .isEqualTo(Relation.BEFORE);
    }

    @Test
    void outcomeConfirmsOnlyAnIdenticalStageTwoResult() {
        var source = day("2026-01-10", Lifecycle.OCCURRED);
        var target = day("2026-01-12", Lifecycle.OCCURRED);
        assertThat(verifier.verify(
                        source,
                        target,
                        Relation.BEFORE,
                        Plausibility.COMPATIBLE,
                        86_400L,
                        List.of("SOURCE_ENDS_BEFORE_TARGET"),
                        "causal-temporal-v1"))
                .isEqualTo(TemporalOutcome.TEMPORAL_CONFIRMED);
        assertThat(verifier.verify(
                        target,
                        source,
                        Relation.AFTER,
                        Plausibility.INCOMPATIBLE,
                        null,
                        List.of("SOURCE_STARTS_AFTER_TARGET"),
                        "causal-temporal-v1"))
                .isEqualTo(TemporalOutcome.TEMPORAL_INCOMPATIBLE);
        assertThat(verifier.verify(
                        source,
                        target,
                        Relation.OVERLAPS,
                        Plausibility.COMPATIBLE,
                        86_400L,
                        List.of("SOURCE_ENDS_BEFORE_TARGET"),
                        "causal-temporal-v1"))
                .isEqualTo(TemporalOutcome.TEMPORAL_ASSESSMENT_MISMATCH);
        assertThat(verifier.verify(
                        source,
                        target,
                        Relation.BEFORE,
                        Plausibility.COMPATIBLE,
                        86_400L,
                        List.of("SOURCE_ENDS_BEFORE_TARGET"),
                        "causal-temporal-v9"))
                .isEqualTo(TemporalOutcome.TEMPORAL_ASSESSMENT_MISMATCH);
        assertThat(verifier.verify(
                        source,
                        target,
                        Relation.INDETERMINATE,
                        Plausibility.INDETERMINATE,
                        null,
                        List.of("OVERLAPPING_RANGES"),
                        "causal-temporal-v1"))
                .isEqualTo(TemporalOutcome.TEMPORAL_ASSESSMENT_MISMATCH);
    }

    @Test
    void mismatchedGapOrReasonCodeIsBlocking() {
        var source = day("2026-01-10", Lifecycle.OCCURRED);
        var target = day("2026-01-12", Lifecycle.OCCURRED);

        assertThat(verifier.verify(
                        source,
                        target,
                        Relation.BEFORE,
                        Plausibility.COMPATIBLE,
                        0L,
                        List.of("SOURCE_ENDS_BEFORE_TARGET"),
                        "causal-temporal-v1"))
                .isEqualTo(TemporalOutcome.TEMPORAL_ASSESSMENT_MISMATCH);
        assertThat(verifier.verify(
                        source,
                        target,
                        Relation.BEFORE,
                        Plausibility.COMPATIBLE,
                        86_400L,
                        List.of("OTHER_REASON"),
                        "causal-temporal-v1"))
                .isEqualTo(TemporalOutcome.TEMPORAL_ASSESSMENT_MISMATCH);
    }

    private static Operand day(String date, Lifecycle lifecycle) {
        var start = at(date);
        return new Operand(start, start.plusSeconds(86_400), Granularity.DAY, lifecycle);
    }

    private static Instant at(String date) {
        return Instant.parse(date + "T00:00:00Z");
    }
}
