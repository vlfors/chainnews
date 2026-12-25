package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEvaluationStatus.ADMISSIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LIFECYCLE_COMPATIBLE;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.LOCATION_NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.PARTICIPANT_MATCH;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TIME_OVERLAP;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_CONFLICT;
import static dev.vlfors.chainnews.events.internal.application.resolution.verification.ResolutionReasonCode.TYPE_MATCH;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResolutionCheckInvariantTest {

    @Test
    void rejectsReasonWhoseExpectedResultDiffers() {
        assertThatThrownBy(() -> ResolutionCheck.pass(TYPE_CONFLICT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requires result FAIL");
    }

    @Test
    void rejectsReasonFromAnotherCheckDimension() {
        assertThatThrownBy(() -> new CandidateEventEvaluation(
                        new UUID(0, 1),
                        1,
                        ResolutionCheck.pass(TIME_OVERLAP),
                        ResolutionCheck.pass(TIME_OVERLAP),
                        ResolutionCheck.pass(PARTICIPANT_MATCH),
                        ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                        ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                        ADMISSIBLE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("typeCheck must use TYPE reason codes");
    }

    @Test
    void acceptsConsistentCheckEvidence() {
        new CandidateEventEvaluation(
                new UUID(0, 1),
                1,
                ResolutionCheck.pass(TYPE_MATCH),
                ResolutionCheck.pass(TIME_OVERLAP),
                ResolutionCheck.pass(PARTICIPANT_MATCH),
                ResolutionCheck.pass(LOCATION_NOT_REQUIRED),
                ResolutionCheck.pass(LIFECYCLE_COMPATIBLE),
                ADMISSIBLE);
    }
}
