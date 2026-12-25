package dev.vlfors.chainnews.events.internal.application.resolution.aggregation;

public enum CanonicalConstraintConflict {
    MISSING_SOURCE_FACTS,
    EVENT_TYPE_MISMATCH,
    TIME_NORMALIZATION_VERSION_MISMATCH,
    DISJOINT_TIME_INTERVALS,
    IDENTITY_RESOLUTION_VERSION_MISMATCH,
    REQUIRED_PARTICIPANT_CONFLICT,
    REQUIRED_LOCATION_CONFLICT
}
