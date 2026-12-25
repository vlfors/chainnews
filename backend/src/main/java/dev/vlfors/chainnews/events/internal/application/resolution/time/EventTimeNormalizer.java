package dev.vlfors.chainnews.events.internal.application.resolution.time;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.MentionedTime;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Converts validated ISO event-time values to canonical UTC intervals.
 */
public final class EventTimeNormalizer {

    public static final String VERSION = "event-time-normalization-v3";

    /**
     * Each version adds bounds only for previously unbounded expressions.
     * Existing intervals retain the same interpretation.
     */
    private static final Set<String> COMPARABLE_VERSIONS =
            Set.of("event-time-normalization-v1", "event-time-normalization-v2", VERSION);

    private final RelativeEventTimeResolver relativeResolver = new RelativeEventTimeResolver();

    /** Whether intervals produced by the two normalization versions may be compared. */
    public static boolean comparable(String left, String right) {
        Objects.requireNonNull(left, "left must not be null");
        Objects.requireNonNull(right, "right must not be null");
        return left.equals(right) || (COMPARABLE_VERSIONS.contains(left) && COMPARABLE_VERSIONS.contains(right));
    }

    /**
     * Normalizes the extracted time and, only when it stays unbounded, resolves
     * an approximate relative expression against the publication time.
     */
    public NormalizedEventTime normalize(MentionedTime time, EventModality modality, PublicationContext publication) {
        var normalized = normalize(time);
        if (normalized.bounded() || publication == null || time.kind() != EventTimeKind.APPROXIMATE) {
            return normalized;
        }
        return relativeResolver
                .resolve(time.expression(), modality, publication)
                .map(interval ->
                        new NormalizedEventTime(time.kind(), TimeGranularity.DAY, Optional.of(interval), VERSION))
                .orElse(normalized);
    }

    public NormalizedEventTime normalize(MentionedTime time) {
        Objects.requireNonNull(time, "time must not be null");

        return switch (time.kind()) {
            case UNKNOWN -> unbounded(time);
            case EXACT -> exact(time);
            case INTERVAL -> bounded(time, requireStart(time), requireEnd(time));
            case APPROXIMATE -> approximate(time);
        };
    }

    private static NormalizedEventTime exact(MentionedTime time) {
        requireKnownGranularity(time);
        if (time.end() != null) {
            throw invalid("EXACT time must not have an end");
        }
        var value = requireStart(time);
        return bounded(time, value, value);
    }

    private static NormalizedEventTime approximate(MentionedTime time) {
        if (time.granularity() == TimeGranularity.UNKNOWN) {
            if (time.start() != null || time.end() != null) {
                throw invalid("APPROXIMATE time with UNKNOWN granularity must not have bounds");
            }
            return unbounded(time);
        }
        if (time.start() == null) {
            if (time.end() != null) {
                throw invalid("APPROXIMATE time end requires a start");
            }
            return unbounded(time);
        }
        parseLowerBound(time.start(), time.granularity());
        if (time.end() == null) {
            return unbounded(time);
        }
        return bounded(time, time.start(), time.end());
    }

    private static NormalizedEventTime bounded(MentionedTime time, String start, String inclusiveEnd) {
        requireKnownGranularity(time);
        var interval = new CanonicalTimeInterval(
                parseLowerBound(start, time.granularity()), parseUpperExclusive(inclusiveEnd, time.granularity()));
        return new NormalizedEventTime(time.kind(), time.granularity(), Optional.of(interval), VERSION);
    }

    private static NormalizedEventTime unbounded(MentionedTime time) {
        return new NormalizedEventTime(time.kind(), time.granularity(), Optional.empty(), VERSION);
    }

    private static Instant parseLowerBound(String value, TimeGranularity granularity) {
        try {
            return switch (granularity) {
                case INSTANT -> Instant.parse(value).truncatedTo(ChronoUnit.MICROS);
                case DAY -> startOfDay(LocalDate.parse(value));
                case MONTH -> startOfDay(YearMonth.parse(value).atDay(1));
                case YEAR -> startOfDay(Year.parse(value).atDay(1));
                case UNKNOWN -> throw invalid("cannot parse a bound with UNKNOWN granularity");
            };
        } catch (DateTimeException exception) {
            throw invalid("invalid " + granularity + " time value: " + value, exception);
        }
    }

    private static Instant parseUpperExclusive(String value, TimeGranularity granularity) {
        try {
            return switch (granularity) {
                case INSTANT ->
                    Instant.parse(value).truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.MICROS);
                case DAY -> startOfDay(LocalDate.parse(value).plusDays(1));
                case MONTH -> startOfDay(YearMonth.parse(value).plusMonths(1).atDay(1));
                case YEAR -> startOfDay(Year.parse(value).plusYears(1).atDay(1));
                case UNKNOWN -> throw invalid("cannot parse a bound with UNKNOWN granularity");
            };
        } catch (DateTimeException | ArithmeticException exception) {
            throw invalid("invalid " + granularity + " time value: " + value, exception);
        }
    }

    private static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static String requireStart(MentionedTime time) {
        return requireText(time.start(), "time start");
    }

    private static String requireEnd(MentionedTime time) {
        return requireText(time.end(), "time end");
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw invalid(name + " must not be blank");
        }
        return value;
    }

    private static void requireKnownGranularity(MentionedTime time) {
        if (time.granularity() == TimeGranularity.UNKNOWN) {
            throw invalid(time.kind() + " time must have known granularity");
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static IllegalArgumentException invalid(String message, Exception cause) {
        return new IllegalArgumentException(message, cause);
    }
}
