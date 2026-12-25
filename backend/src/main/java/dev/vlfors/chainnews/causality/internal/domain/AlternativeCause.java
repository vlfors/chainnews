package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;

/** A competing explanation of the target; never becomes a new Event or candidate. */
public record AlternativeCause(
        String description, List<String> evidenceIds, RelativePlausibility relativePlausibility) {
    public enum RelativePlausibility {
        LOWER,
        COMPARABLE,
        HIGHER,
        UNKNOWN
    }

    public AlternativeCause {
        Objects.requireNonNull(description, "description must not be null");
        evidenceIds = List.copyOf(evidenceIds);
        Objects.requireNonNull(relativePlausibility, "relativePlausibility must not be null");
    }
}
