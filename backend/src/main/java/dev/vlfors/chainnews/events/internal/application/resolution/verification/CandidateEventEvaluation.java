package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.resolution.ResolutionCheckResult;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Complete deterministic evidence for accepting or rejecting one candidate. */
public record CandidateEventEvaluation(
        UUID eventId,
        long eventMembershipVersion,
        ResolutionCheck typeCheck,
        ResolutionCheck timeCheck,
        ResolutionCheck participantCheck,
        ResolutionCheck locationCheck,
        ResolutionCheck lifecycleCheck,
        CandidateEvaluationStatus status) {

    public CandidateEventEvaluation {
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (eventMembershipVersion < 0) {
            throw new IllegalArgumentException("eventMembershipVersion must not be negative");
        }
        Objects.requireNonNull(typeCheck, "typeCheck must not be null");
        Objects.requireNonNull(timeCheck, "timeCheck must not be null");
        Objects.requireNonNull(participantCheck, "participantCheck must not be null");
        Objects.requireNonNull(locationCheck, "locationCheck must not be null");
        Objects.requireNonNull(lifecycleCheck, "lifecycleCheck must not be null");
        Objects.requireNonNull(status, "status must not be null");
        requireDimension(typeCheck, ResolutionCheckDimension.TYPE, "typeCheck");
        requireDimension(timeCheck, ResolutionCheckDimension.TIME, "timeCheck");
        requireDimension(participantCheck, ResolutionCheckDimension.PARTICIPANT, "participantCheck");
        requireDimension(locationCheck, ResolutionCheckDimension.LOCATION, "locationCheck");
        requireDimension(lifecycleCheck, ResolutionCheckDimension.LIFECYCLE, "lifecycleCheck");
        validateStatus(status, List.of(typeCheck, timeCheck, participantCheck, locationCheck, lifecycleCheck));
    }

    private static void requireDimension(ResolutionCheck check, ResolutionCheckDimension expected, String name) {
        if (check.reason().dimension() != expected) {
            throw new IllegalArgumentException(name + " must use " + expected + " reason codes");
        }
    }

    private static void validateStatus(CandidateEvaluationStatus status, List<ResolutionCheck> checks) {
        var hasFail = checks.stream().anyMatch(check -> check.result() == ResolutionCheckResult.FAIL);
        var hasUnknown = checks.stream().anyMatch(check -> check.result() == ResolutionCheckResult.UNKNOWN);
        switch (status) {
            case ADMISSIBLE -> {
                if (hasFail || hasUnknown) {
                    throw new IllegalArgumentException("ADMISSIBLE requires every check to pass");
                }
            }
            case REJECTED -> {
                if (!hasFail) {
                    throw new IllegalArgumentException("REJECTED requires at least one failed check");
                }
            }
            case UNKNOWN -> {
                if (hasFail || !hasUnknown) {
                    throw new IllegalArgumentException(
                            "UNKNOWN requires no failed checks and at least one unknown check");
                }
            }
            case INCONSISTENT -> {
                // Canonical Event consistency is external to individual checks.
            }
        }
    }
}
