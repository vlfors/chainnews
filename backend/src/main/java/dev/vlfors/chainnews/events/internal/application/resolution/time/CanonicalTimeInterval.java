package dev.vlfors.chainnews.events.internal.application.resolution.time;

import java.time.Instant;
import java.util.Objects;

/**
 * Canonical UTC interval using half-open bounds
 * {@code [startInclusive, endExclusive)}.
 */
public record CanonicalTimeInterval(Instant startInclusive, Instant endExclusive) {

    public CanonicalTimeInterval {
        Objects.requireNonNull(startInclusive, "startInclusive must not be null");
        Objects.requireNonNull(endExclusive, "endExclusive must not be null");
        if (!startInclusive.isBefore(endExclusive)) {
            throw new IllegalArgumentException("startInclusive must be before endExclusive");
        }
    }

    public boolean overlaps(CanonicalTimeInterval other) {
        Objects.requireNonNull(other, "other must not be null");
        return startInclusive.isBefore(other.endExclusive) && other.startInclusive.isBefore(endExclusive);
    }
}
