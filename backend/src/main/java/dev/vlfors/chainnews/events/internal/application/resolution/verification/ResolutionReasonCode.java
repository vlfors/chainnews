package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult;

import static dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult.FAIL;
import static dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult.PASS;
import static dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult.UNKNOWN;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheckDimension.LIFECYCLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheckDimension.LOCATION;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheckDimension.PARTICIPANT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheckDimension.TIME;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionCheckDimension.TYPE;

/** Stable machine-readable reason for an individual resolution check. */
public enum ResolutionReasonCode {
    TYPE_MATCH(TYPE, PASS),
    TYPE_CONFLICT(TYPE, FAIL),
    TIME_OVERLAP(TIME, PASS),
    TIME_RESTATED_CAUSE_WINDOW(TIME, PASS),
    TIME_RESTATED_CAUSE_CONTENT_MATCH(TIME, PASS),
    TIME_CONTENT_IDENTITY_MATCH(TIME, PASS),
    TIME_PROVISIONAL_EVENT_COMPLETED(TIME, PASS),
    TIME_CONFLICT(TIME, FAIL),
    TIME_UNKNOWN(TIME, UNKNOWN),
    TIME_NORMALIZATION_VERSION_MISMATCH(TIME, UNKNOWN),
    PARTICIPANT_MATCH(PARTICIPANT, PASS),
    PARTICIPANT_CONTENT_IDENTITY_MATCH(PARTICIPANT, PASS),
    PARTICIPANT_PROVISIONAL_EVENT_COMPLETED(PARTICIPANT, PASS),
    PARTICIPANT_RESTATED_CAUSE_PROVISIONAL(PARTICIPANT, PASS),
    PARTICIPANT_RESTATED_CAUSE_CONTENT_MATCH(PARTICIPANT, PASS),
    /** REL-65: a restated cause names a catalog relative of the participant (crude oil vs Brent). */
    PARTICIPANT_RESTATED_CAUSE_RELATED(PARTICIPANT, PASS),
    PARTICIPANT_CONFLICT(PARTICIPANT, FAIL),
    PARTICIPANT_UNKNOWN(PARTICIPANT, UNKNOWN),
    PARTICIPANT_NOT_REQUIRED(PARTICIPANT, PASS),
    PARTICIPANT_IDENTITY_RESOLUTION_VERSION_MISMATCH(PARTICIPANT, UNKNOWN),
    PARTICIPANT_UNSUPPORTED_EVENT_TYPE(PARTICIPANT, UNKNOWN),
    LOCATION_MATCH(LOCATION, PASS),
    LOCATION_CONFLICT(LOCATION, FAIL),
    LOCATION_UNKNOWN(LOCATION, UNKNOWN),
    LOCATION_NOT_REQUIRED(LOCATION, PASS),
    LOCATION_IDENTITY_RESOLUTION_VERSION_MISMATCH(LOCATION, UNKNOWN),
    LOCATION_UNSUPPORTED_EVENT_TYPE(LOCATION, UNKNOWN),
    LIFECYCLE_COMPATIBLE(LIFECYCLE, PASS),
    LIFECYCLE_REGRESSION(LIFECYCLE, FAIL);

    private final ResolutionCheckDimension dimension;
    private final ResolutionCheckResult expectedResult;

    ResolutionReasonCode(ResolutionCheckDimension dimension, ResolutionCheckResult expectedResult) {
        this.dimension = dimension;
        this.expectedResult = expectedResult;
    }

    public ResolutionCheckDimension dimension() {
        return dimension;
    }

    public ResolutionCheckResult expectedResult() {
        return expectedResult;
    }
}
