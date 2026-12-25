package dev.vlfors.chainnews.validation.internal.application.verification;

import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

/**
 * Independent re-implementation of the stage-2 temporal algorithm {@code causal-temporal-v1} over
 * the exact stored operands; it never imports causality code. An interval is the range of possible
 * moments; a relation holds only when it holds for every admissible moment.
 */
public final class TemporalVerifier {
    public static final String UPSTREAM_POLICY = "causal-temporal-v1";

    public enum Granularity {
        INSTANT,
        DAY,
        MONTH,
        YEAR,
        UNKNOWN
    }

    public enum Lifecycle {
        PLANNED,
        ONGOING,
        OCCURRED,
        UNKNOWN
    }

    public enum Relation {
        BEFORE,
        OVERLAPS,
        STARTED_BEFORE,
        SAME_START,
        AFTER,
        INDETERMINATE
    }

    public enum Plausibility {
        COMPATIBLE,
        INCOMPATIBLE,
        INDETERMINATE
    }

    /** Normalized UTC operand; for {@code ONGOING} the end is only an observation boundary. */
    public record Operand(Instant start, Instant endExclusive, Granularity granularity, Lifecycle lifecycle) {
        public Operand {
            Objects.requireNonNull(granularity, "granularity must not be null");
            Objects.requireNonNull(lifecycle, "lifecycle must not be null");
        }
    }

    public record Computed(Relation relation, Plausibility plausibility, Long gapSeconds, List<String> reasonCodes) {
        public Computed {
            reasonCodes = List.copyOf(reasonCodes);
        }
    }

    public Computed compute(Operand source, Operand target) {
        if (source.start() == null
                || target.start() == null
                || source.granularity() == Granularity.UNKNOWN
                || target.granularity() == Granularity.UNKNOWN) {
            return result(Relation.INDETERMINATE, Plausibility.INDETERMINATE, null, "UNKNOWN_TIME");
        }
        var targetStartRangeEnd = startRangeEnd(target);
        if (!source.start().isBefore(targetStartRangeEnd)) {
            return result(Relation.AFTER, Plausibility.INCOMPATIBLE, null, "SOURCE_STARTS_AFTER_TARGET");
        }
        if (source.granularity() == Granularity.INSTANT
                && target.granularity() == Granularity.INSTANT
                && source.start().equals(target.start())) {
            return result(Relation.SAME_START, Plausibility.INDETERMINATE, 0L, "SAME_INSTANT");
        }
        if (source.lifecycle() == Lifecycle.OCCURRED
                && source.endExclusive() != null
                && !source.endExclusive().isAfter(target.start())) {
            return result(
                    Relation.BEFORE,
                    Plausibility.COMPATIBLE,
                    Duration.between(source.endExclusive(), target.start()).toSeconds(),
                    "SOURCE_ENDS_BEFORE_TARGET");
        }
        if (source.lifecycle() == Lifecycle.ONGOING && !startRangeEnd(source).isAfter(target.start())) {
            var gap = Duration.between(startRangeEnd(source), target.start()).toSeconds();
            if (source.endExclusive() != null && !source.endExclusive().isBefore(targetStartRangeEnd)) {
                return result(Relation.OVERLAPS, Plausibility.COMPATIBLE, gap, "ONGOING_COVERS_TARGET_START");
            }
            return result(Relation.STARTED_BEFORE, Plausibility.COMPATIBLE, gap, "ONGOING_STARTED_BEFORE_TARGET");
        }
        return result(Relation.INDETERMINATE, Plausibility.INDETERMINATE, null, "OVERLAPPING_RANGES");
    }

    /**
     * Verifies the complete stage-2 result; any disagreement in relation, plausibility, gap, reason
     * codes or policy version is a blocking {@code TEMPORAL_ASSESSMENT_MISMATCH}.
     */
    public TemporalOutcome verify(
            Operand source,
            Operand target,
            Relation upstreamRelation,
            Plausibility upstreamPlausibility,
            Long upstreamGapSeconds,
            List<String> upstreamReasonCodes,
            String upstreamPolicyVersion) {
        var computed = compute(source, target);
        if (!UPSTREAM_POLICY.equals(upstreamPolicyVersion)
                || computed.relation() != upstreamRelation
                || computed.plausibility() != upstreamPlausibility
                || !Objects.equals(computed.gapSeconds(), upstreamGapSeconds)
                || !computed.reasonCodes().equals(upstreamReasonCodes)) {
            return TemporalOutcome.TEMPORAL_ASSESSMENT_MISMATCH;
        }
        return switch (computed.plausibility()) {
            case COMPATIBLE -> TemporalOutcome.TEMPORAL_CONFIRMED;
            case INCOMPATIBLE -> TemporalOutcome.TEMPORAL_INCOMPATIBLE;
            case INDETERMINATE -> TemporalOutcome.TEMPORAL_INDETERMINATE;
        };
    }

    private static Computed result(Relation relation, Plausibility plausibility, Long gapSeconds, String reasonCode) {
        return new Computed(relation, plausibility, gapSeconds, List.of(reasonCode));
    }

    /** End of the range of possible start moments: the interval for OCCURRED, one unit for ONGOING. */
    static Instant startRangeEnd(Operand time) {
        if (time.lifecycle() != Lifecycle.ONGOING && time.endExclusive() != null) return time.endExclusive();
        var utc = time.start().atOffset(ZoneOffset.UTC);
        return switch (time.granularity()) {
            case INSTANT -> time.start().plusSeconds(1);
            case DAY -> utc.plusDays(1).toInstant();
            case MONTH -> utc.plusMonths(1).toInstant();
            case YEAR -> utc.plusYears(1).toInstant();
            case UNKNOWN -> throw new IllegalArgumentException("unknown granularity has no start range");
        };
    }
}
