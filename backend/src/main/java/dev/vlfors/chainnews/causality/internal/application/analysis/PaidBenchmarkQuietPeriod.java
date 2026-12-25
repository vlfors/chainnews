package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.time.Duration;
import java.time.Instant;

/**
 * REL-80: a paid benchmark names its quiet period. The test profile's zero wait is not inherited
 * unless the run is explicitly diagnostic.
 */
public final class PaidBenchmarkQuietPeriod {
    private PaidBenchmarkQuietPeriod() {}

    public static void require(Duration quietPeriod, Duration maxWait, boolean diagnosticZeroQuiet) {
        if (quietPeriod == null || maxWait == null) {
            throw new IllegalStateException("a paid benchmark must set a quiet period and a max wait");
        }
        if (quietPeriod.isZero() && !diagnosticZeroQuiet) {
            throw new IllegalStateException("a paid benchmark cannot inherit a zero quiet period");
        }
        if (maxWait.compareTo(quietPeriod) < 0) {
            throw new IllegalStateException("max wait must cover the quiet period");
        }
    }

    /** Ready only when the fingerprint is still current and the quiet period has elapsed. */
    public static boolean ready(
            Instant lastChange,
            Instant now,
            Duration quietPeriod,
            String queuedFingerprint,
            String currentFingerprint) {
        if (queuedFingerprint == null || !queuedFingerprint.equals(currentFingerprint)) return false;
        return !now.isBefore(lastChange.plus(quietPeriod));
    }
}
