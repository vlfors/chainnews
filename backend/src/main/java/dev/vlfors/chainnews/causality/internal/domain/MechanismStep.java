package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;

/**
 * One link of a mechanism chain; refs are {@code SOURCE}, {@code TARGET} or an intermediate node id.
 * {@code evidenceIds} is a denormalized consistency field: it must equal the ids of the typed
 * links targeting {@link #stepRef()}.
 */
public record MechanismStep(
        int sequence,
        String causeRef,
        String effectRef,
        String change,
        List<String> evidenceIds,
        Support support,
        List<String> uncertainties) {
    public static final String SOURCE = "SOURCE";
    public static final String TARGET = "TARGET";

    /** {@code CONTESTED}: material unresolved support and counter evidence. */
    public enum Support {
        SUPPORTED,
        PARTIALLY_SUPPORTED,
        HYPOTHETICAL,
        CONTESTED
    }

    public MechanismStep {
        Objects.requireNonNull(causeRef, "causeRef must not be null");
        Objects.requireNonNull(effectRef, "effectRef must not be null");
        Objects.requireNonNull(change, "change must not be null");
        evidenceIds = List.copyOf(evidenceIds);
        Objects.requireNonNull(support, "support must not be null");
        uncertainties = List.copyOf(uncertainties);
    }

    public static String stepRef(int sequence) {
        return "s" + sequence;
    }

    public String stepRef() {
        return stepRef(sequence);
    }

    public boolean evidenceBacked() {
        return (support == Support.SUPPORTED || support == Support.PARTIALLY_SUPPORTED) && !evidenceIds.isEmpty();
    }
}
