package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/** Audit record of a relation claim draft that failed the trust boundary; mentions are unaffected. */
public record RejectedRelationClaim(int claimIndex, String reason) {

    public RejectedRelationClaim {
        Objects.requireNonNull(reason, "reason must not be null");
    }
}
