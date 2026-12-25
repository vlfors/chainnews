package dev.vlfors.chainnews.events.internal.application.resolution.time;

import dev.vlfors.chainnews.events.internal.application.extraction.EventTimeKind;
import dev.vlfors.chainnews.events.internal.application.extraction.TimeGranularity;

import java.util.Objects;
import java.util.Optional;

/**
 * Versioned deterministic interpretation of an extracted event time.
 *
 * <p>An empty interval is intentional for an unknown time or an approximate
 * time without two trustworthy normalized bounds.</p>
 */
public record NormalizedEventTime(
        EventTimeKind sourceKind,
        TimeGranularity sourceGranularity,
        Optional<CanonicalTimeInterval> interval,
        String normalizationVersion) {

    public NormalizedEventTime {
        Objects.requireNonNull(sourceKind, "sourceKind must not be null");
        Objects.requireNonNull(sourceGranularity, "sourceGranularity must not be null");
        interval = Objects.requireNonNull(interval, "interval must not be null");
        normalizationVersion = requireText(normalizationVersion, "normalizationVersion");
        validateShape(sourceKind, sourceGranularity, interval);
    }

    public boolean bounded() {
        return interval.isPresent();
    }

    private static void validateShape(
            EventTimeKind kind, TimeGranularity granularity, Optional<CanonicalTimeInterval> interval) {
        if (kind == EventTimeKind.UNKNOWN) {
            if (granularity != TimeGranularity.UNKNOWN || interval.isPresent()) {
                throw new IllegalArgumentException("UNKNOWN time must have UNKNOWN granularity and no interval");
            }
            return;
        }
        if (kind == EventTimeKind.EXACT || kind == EventTimeKind.INTERVAL) {
            if (granularity == TimeGranularity.UNKNOWN || interval.isEmpty()) {
                throw new IllegalArgumentException(kind + " time must have known granularity and an interval");
            }
        }
        if (interval.isPresent() && granularity == TimeGranularity.UNKNOWN) {
            throw new IllegalArgumentException("a bounded time must have known granularity");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
