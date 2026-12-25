package dev.vlfors.chainnews.events.internal.application.extraction;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Applies deterministic structural, format and source-grounding checks to an
 * event time proposed by an extractor.
 */
public final class EventTimeValidator {

    public MentionedTimeDraft validate(MentionedTimeDraft time, Set<String> evidenceSegmentIds) {
        Objects.requireNonNull(time, "time must not be null");
        Objects.requireNonNull(evidenceSegmentIds, "evidenceSegmentIds must not be null");
        if (time.kind() == null) {
            throw new IllegalArgumentException("time kind must not be null");
        }
        if (time.granularity() == null) {
            throw new IllegalArgumentException("time granularity must not be null");
        }

        switch (time.kind()) {
            case EXACT -> validateExact(time, evidenceSegmentIds);
            case APPROXIMATE -> validateApproximate(time, evidenceSegmentIds);
            case INTERVAL -> validateInterval(time, evidenceSegmentIds);
            case UNKNOWN -> validateUnknown(time);
        }
        return time;
    }

    void validateSourceText(MentionedTimeDraft time, Map<String, ArticleSegment> segmentsById) {
        Objects.requireNonNull(time, "time must not be null");
        Objects.requireNonNull(segmentsById, "segmentsById must not be null");
        if (time.kind() == EventTimeKind.UNKNOWN) {
            return;
        }

        var segment = segmentsById.get(time.segmentId());
        if (segment == null) {
            throw new IllegalArgumentException("unknown time expression segmentId: " + time.segmentId());
        }
        if (!segment.text().contains(time.expression())) {
            throw new IllegalArgumentException("time expression must occur verbatim in segment " + time.segmentId());
        }
    }

    private static void validateExact(MentionedTimeDraft time, Set<String> evidenceSegmentIds) {
        requireSourceReference(time, evidenceSegmentIds);
        requireKnownGranularity(time.granularity(), EventTimeKind.EXACT);
        validateNormalizedValue(requireText(time.start(), "time start"), time.granularity(), "time start");
        requireAbsent(time.end(), "time end", EventTimeKind.EXACT);
    }

    private static void validateApproximate(MentionedTimeDraft time, Set<String> evidenceSegmentIds) {
        requireSourceReference(time, evidenceSegmentIds);
        if (time.granularity() == TimeGranularity.UNKNOWN) {
            requireAbsent(time.start(), "time start", EventTimeKind.APPROXIMATE);
            requireAbsent(time.end(), "time end", EventTimeKind.APPROXIMATE);
            return;
        }

        if (time.start() == null) {
            if (time.end() != null) {
                throw new IllegalArgumentException("time start is required when approximate time end is set");
            }
            return;
        }

        var start = requireText(time.start(), "time start");
        validateNormalizedValue(start, time.granularity(), "time start");
        if (time.end() != null) {
            var end = requireText(time.end(), "time end");
            validateNormalizedValue(end, time.granularity(), "time end");
            requireOrdered(start, end, time.granularity());
        }
    }

    private static void validateInterval(MentionedTimeDraft time, Set<String> evidenceSegmentIds) {
        requireSourceReference(time, evidenceSegmentIds);
        requireKnownGranularity(time.granularity(), EventTimeKind.INTERVAL);
        var start = requireText(time.start(), "time start");
        var end = requireText(time.end(), "time end");
        validateNormalizedValue(start, time.granularity(), "time start");
        validateNormalizedValue(end, time.granularity(), "time end");
        requireOrdered(start, end, time.granularity());
    }

    private static void validateUnknown(MentionedTimeDraft time) {
        if (time.granularity() != TimeGranularity.UNKNOWN) {
            throw new IllegalArgumentException("time granularity must be UNKNOWN for UNKNOWN time");
        }
        requireAbsent(time.expression(), "time expression", EventTimeKind.UNKNOWN);
        requireAbsent(time.start(), "time start", EventTimeKind.UNKNOWN);
        requireAbsent(time.end(), "time end", EventTimeKind.UNKNOWN);
        requireAbsent(time.segmentId(), "time segmentId", EventTimeKind.UNKNOWN);
    }

    private static void requireSourceReference(MentionedTimeDraft time, Set<String> evidenceSegmentIds) {
        requireText(time.expression(), "time expression");
        var segmentId = requireText(time.segmentId(), "time segmentId");
        if (!evidenceSegmentIds.contains(segmentId)) {
            throw new IllegalArgumentException("time segmentId must be included in evidence");
        }
    }

    private static void requireKnownGranularity(TimeGranularity granularity, EventTimeKind kind) {
        if (granularity == TimeGranularity.UNKNOWN) {
            throw new IllegalArgumentException("time granularity must be known for " + kind + " time");
        }
    }

    private static void validateNormalizedValue(String value, TimeGranularity granularity, String field) {
        try {
            switch (granularity) {
                case INSTANT -> Instant.parse(value);
                case DAY -> LocalDate.parse(value);
                case MONTH -> YearMonth.parse(value);
                case YEAR -> Year.parse(value);
                case UNKNOWN ->
                    throw new IllegalArgumentException("time granularity must be known when " + field + " is set");
            }
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException(field + " has invalid " + granularity + " format: " + value, exception);
        }
    }

    private static void requireOrdered(String start, String end, TimeGranularity granularity) {
        var ordered = switch (granularity) {
            case INSTANT -> !Instant.parse(start).isAfter(Instant.parse(end));
            case DAY -> !LocalDate.parse(start).isAfter(LocalDate.parse(end));
            case MONTH -> !YearMonth.parse(start).isAfter(YearMonth.parse(end));
            case YEAR -> !Year.parse(start).isAfter(Year.parse(end));
            case UNKNOWN -> throw new IllegalArgumentException("time granularity must be known for a bounded time");
        };
        if (!ordered) {
            throw new IllegalArgumentException("time start must not be after time end");
        }
    }

    private static String requireText(String value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static void requireAbsent(String value, String field, EventTimeKind kind) {
        if (value != null) {
            throw new IllegalArgumentException(field + " must be null for " + kind + " time");
        }
    }
}
