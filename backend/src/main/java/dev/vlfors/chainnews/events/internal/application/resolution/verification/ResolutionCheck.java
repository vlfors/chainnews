package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult;

import java.util.Objects;

/** Result and auditable reason of one deterministic verification dimension. */
public record ResolutionCheck(ResolutionCheckResult result, ResolutionReasonCode reason) {

    public ResolutionCheck {
        Objects.requireNonNull(result, "result must not be null");
        Objects.requireNonNull(reason, "reason must not be null");
        if (reason.expectedResult() != result) {
            throw new IllegalArgumentException(reason + " requires result " + reason.expectedResult());
        }
    }

    public static ResolutionCheck pass(ResolutionReasonCode reason) {
        return new ResolutionCheck(ResolutionCheckResult.PASS, reason);
    }

    public static ResolutionCheck fail(ResolutionReasonCode reason) {
        return new ResolutionCheck(ResolutionCheckResult.FAIL, reason);
    }

    public static ResolutionCheck unknown(ResolutionReasonCode reason) {
        return new ResolutionCheck(ResolutionCheckResult.UNKNOWN, reason);
    }
}
