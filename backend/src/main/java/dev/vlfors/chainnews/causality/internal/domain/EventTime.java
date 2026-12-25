package dev.vlfors.chainnews.causality.internal.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Normalized UTC time facts of an Event. {@code [start, endExclusive)} is the range of
 * possible moments; for {@code ONGOING} the end is only an observation boundary.
 */
public record EventTime(
        Instant start,
        Instant endExclusive,
        Granularity granularity,
        Lifecycle lifecycle,
        String temporalKind,
        Instant observationTime,
        String relativeOrder) {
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

    public EventTime(Instant start, Instant endExclusive, Granularity granularity, Lifecycle lifecycle) {
        this(start, endExclusive, granularity, lifecycle, null, null, null);
    }

    public EventTime {
        Objects.requireNonNull(granularity, "granularity must not be null");
        Objects.requireNonNull(lifecycle, "lifecycle must not be null");
        if (start != null && endExclusive != null && !start.isBefore(endExclusive)) {
            throw new IllegalArgumentException("start must precede endExclusive");
        }
    }
}
