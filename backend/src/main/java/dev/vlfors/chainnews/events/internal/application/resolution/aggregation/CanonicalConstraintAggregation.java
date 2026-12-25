package dev.vlfors.chainnews.events.internal.application.resolution.aggregation;

import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventConsistencyStatus;

import java.util.Objects;
import java.util.Set;

public record CanonicalConstraintAggregation(
        String aggregationVersion,
        int sourceMentionCount,
        NormalizedEventTime time,
        ConfirmedIdentityFacts identities,
        EventConsistencyStatus consistencyStatus,
        Set<CanonicalConstraintConflict> conflicts) {

    public CanonicalConstraintAggregation {
        if (aggregationVersion == null || aggregationVersion.isBlank()) {
            throw new IllegalArgumentException("aggregationVersion must not be blank");
        }
        if (sourceMentionCount < 0) {
            throw new IllegalArgumentException("sourceMentionCount must not be negative");
        }
        Objects.requireNonNull(time, "time must not be null");
        Objects.requireNonNull(identities, "identities must not be null");
        Objects.requireNonNull(consistencyStatus, "consistencyStatus must not be null");
        conflicts = Set.copyOf(Objects.requireNonNull(conflicts, "conflicts must not be null"));
        if ((consistencyStatus == EventConsistencyStatus.CONSISTENT) != conflicts.isEmpty()) {
            throw new IllegalArgumentException("CONSISTENT requires no conflicts and INCONSISTENT requires conflicts");
        }
    }
}
