package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * REL-60: when a target group becomes available for analysis. Every change of the target (a new generation)
 * pushes analysis back to {@code now + quietPeriod}, but never past {@code pendingSince + maxWait}, the first
 * unanalysed change — so a busy target is still analysed. A zero quiet period, or a non-online group, does not
 * wait.
 */
public record GroupDebounce(Duration quietPeriod, Duration maxWait) {
    public static final GroupDebounce NONE = new GroupDebounce(Duration.ZERO, Duration.ZERO);

    public GroupDebounce {
        Objects.requireNonNull(quietPeriod, "quietPeriod must not be null");
        Objects.requireNonNull(maxWait, "maxWait must not be null");
        if (quietPeriod.isNegative() || maxWait.isNegative() || maxWait.compareTo(quietPeriod) < 0) {
            throw new IllegalArgumentException("maxWait must be at least quietPeriod, both non-negative");
        }
    }

    public Instant availableAt(boolean online, Instant now, Instant pendingSince) {
        if (!online || quietPeriod.isZero()) return now;
        var quiet = now.plus(quietPeriod);
        var deadline = pendingSince.plus(maxWait);
        var at = quiet.isBefore(deadline) ? quiet : deadline;
        return at.isBefore(now) ? now : at;
    }
}
