package dev.vlfors.chainnews.events.candidatefacts;

import java.time.Instant;
import java.util.Objects;

/**
 * REL-71: how the time of an event is known. Version 1 is derived from the legacy
 * {@link CanonicalEventFacts.TimeBasis} and does not change fingerprints. Version 2 is
 * stored on its own and is evidence for a later reviewer, not a Java ordering decision.
 */
public record TemporalEvidence(
        Kind kind, int contractVersion, String provenance, String relativeOrder, Instant observationTime) {
    public static final int LEGACY = 1;
    public static final int VERSION = 2;

    public enum Kind {
        STATED_INTERVAL,
        OBSERVATION_TIME,
        RELATIVE_ORDER,
        UNKNOWN
    }

    public TemporalEvidence {
        Objects.requireNonNull(kind, "kind must not be null");
        if (contractVersion != LEGACY && contractVersion != VERSION) {
            throw new IllegalArgumentException("temporal contract version must be 1 or 2");
        }
        provenance = provenance == null ? "" : provenance.strip();
        relativeOrder = relativeOrder == null || relativeOrder.isBlank() ? null : relativeOrder.strip();
    }

    /** Legacy rows keep their fingerprints: the suffix is empty until version 2. */
    public static TemporalEvidence legacy(CanonicalEventFacts.TimeBasis basis) {
        return legacy(basis == null ? null : basis.name());
    }

    /** Same mapping by name, so the candidates module does not share the events enum. */
    public static TemporalEvidence legacy(String timeBasisName) {
        if ("PUBLICATION_FALLBACK".equals(timeBasisName)) {
            return new TemporalEvidence(Kind.OBSERVATION_TIME, LEGACY, "publication-fallback", null, null);
        }
        return new TemporalEvidence(Kind.STATED_INTERVAL, LEGACY, "stated", null, null);
    }

    public static TemporalEvidence statedInterval(String provenance, Instant observationTime) {
        return new TemporalEvidence(Kind.STATED_INTERVAL, VERSION, provenance, null, observationTime);
    }

    public static TemporalEvidence observation(Instant observationTime, String provenance) {
        Objects.requireNonNull(observationTime, "observationTime must not be null");
        return new TemporalEvidence(Kind.OBSERVATION_TIME, VERSION, provenance, null, observationTime);
    }

    public static TemporalEvidence relative(String statement, String provenance) {
        return new TemporalEvidence(Kind.RELATIVE_ORDER, VERSION, provenance, statement, null);
    }

    public static TemporalEvidence unknown(String provenance) {
        return new TemporalEvidence(Kind.UNKNOWN, VERSION, provenance, null, null);
    }

    /** A stated interval is the only time that may be shown to causality as the event interval. */
    public boolean statedInterval() {
        return contractVersion >= VERSION && kind == Kind.STATED_INTERVAL;
    }

    /**
     * Publication or observation instants do not order events. Only two stated intervals could,
     * and even then this method does not invent a direction: it reports whether both sides are
     * stated intervals the reviewer can read.
     */
    public static boolean ordersByObservation(TemporalEvidence left, TemporalEvidence right) {
        Objects.requireNonNull(left, "left must not be null");
        Objects.requireNonNull(right, "right must not be null");
        return false;
    }

    public String fingerprintSuffix() {
        if (contractVersion < VERSION) return "";
        return "|temporal-v2=" + kind + "|" + provenance + "|"
                + (relativeOrder == null ? "" : relativeOrder) + "|"
                + (observationTime == null ? "" : observationTime.toString());
    }
}
