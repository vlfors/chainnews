package dev.vlfors.chainnews.causality.internal.application.temporal;

import dev.vlfors.chainnews.causality.internal.application.analysis.AnalyzerDescriptor;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalysisInput;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalysisOutput;
import dev.vlfors.chainnews.causality.internal.application.analysis.RelationAnalyzer;
import dev.vlfors.chainnews.causality.internal.domain.EventTime;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment.Plausibility;
import dev.vlfors.chainnews.causality.internal.domain.TemporalAssessment.Relation;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic temporal analysis. An interval is the range of possible moments; a relation
 * is reported only when it holds for every admissible moment, otherwise INDETERMINATE.
 */
public final class TemporalRelationAnalyzer
        implements RelationAnalyzer<TemporalRelationAnalyzer.Input, TemporalRelationAnalyzer.Output> {
    public static final String POLICY_VERSION = "causal-temporal-v1";

    private final String policyVersion;

    public TemporalRelationAnalyzer(String policyVersion) {
        this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion must not be null");
    }

    public record Input(EventTime source, EventTime target) implements RelationAnalysisInput {
        public Input {
            Objects.requireNonNull(source, "source must not be null");
            Objects.requireNonNull(target, "target must not be null");
        }
    }

    public record Output(TemporalAssessment assessment) implements RelationAnalysisOutput {}

    @Override
    public AnalyzerDescriptor descriptor() {
        return new AnalyzerDescriptor("temporal", policyVersion, Map.of("intervals", "half-open-utc"));
    }

    @Override
    public Output analyze(Input input) {
        return new Output(assess(input.source(), input.target()));
    }

    public TemporalAssessment assess(EventTime source, EventTime target) {
        if (source.start() == null
                || target.start() == null
                || source.granularity() == EventTime.Granularity.UNKNOWN
                || target.granularity() == EventTime.Granularity.UNKNOWN) {
            return result(Relation.INDETERMINATE, Plausibility.INDETERMINATE, null, "UNKNOWN_TIME");
        }
        var targetStartRangeEnd = startRangeEnd(target);
        if (!source.start().isBefore(targetStartRangeEnd)) {
            return result(Relation.AFTER, Plausibility.INCOMPATIBLE, null, "SOURCE_STARTS_AFTER_TARGET");
        }
        if (source.granularity() == EventTime.Granularity.INSTANT
                && target.granularity() == EventTime.Granularity.INSTANT
                && source.start().equals(target.start())) {
            return result(Relation.SAME_START, Plausibility.INDETERMINATE, 0L, "SAME_INSTANT");
        }
        if (source.lifecycle() == EventTime.Lifecycle.OCCURRED
                && source.endExclusive() != null
                && !source.endExclusive().isAfter(target.start())) {
            return result(
                    Relation.BEFORE,
                    Plausibility.COMPATIBLE,
                    Duration.between(source.endExclusive(), target.start()).toSeconds(),
                    "SOURCE_ENDS_BEFORE_TARGET");
        }
        if (source.lifecycle() == EventTime.Lifecycle.ONGOING
                && !startRangeEnd(source).isAfter(target.start())) {
            var gap = Duration.between(startRangeEnd(source), target.start()).toSeconds();
            if (source.endExclusive() != null && !source.endExclusive().isBefore(targetStartRangeEnd)) {
                return result(Relation.OVERLAPS, Plausibility.COMPATIBLE, gap, "ONGOING_COVERS_TARGET_START");
            }
            return result(Relation.STARTED_BEFORE, Plausibility.COMPATIBLE, gap, "ONGOING_STARTED_BEFORE_TARGET");
        }
        return result(Relation.INDETERMINATE, Plausibility.INDETERMINATE, null, "OVERLAPPING_RANGES");
    }

    /** End of the range of possible start moments: the interval for OCCURRED, one unit for ONGOING. */
    static Instant startRangeEnd(EventTime time) {
        if (time.lifecycle() != EventTime.Lifecycle.ONGOING && time.endExclusive() != null) return time.endExclusive();
        var utc = time.start().atOffset(ZoneOffset.UTC);
        return switch (time.granularity()) {
            case INSTANT -> time.start().plusSeconds(1);
            case DAY -> utc.plusDays(1).toInstant();
            case MONTH -> utc.plusMonths(1).toInstant();
            case YEAR -> utc.plusYears(1).toInstant();
            case UNKNOWN -> throw new IllegalArgumentException("unknown granularity has no start range");
        };
    }

    private TemporalAssessment result(Relation relation, Plausibility plausibility, Long gap, String reason) {
        return new TemporalAssessment(relation, plausibility, gap, List.of(reason), policyVersion);
    }
}
