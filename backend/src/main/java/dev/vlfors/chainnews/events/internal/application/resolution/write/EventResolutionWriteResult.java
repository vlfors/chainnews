package dev.vlfors.chainnews.events.internal.application.resolution.write;

import dev.vlfors.chainnews.events.internal.application.resolution.decision.EventResolutionOutcome;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Persisted atomic outcome, including IDs allocated by the first attempt. */
public record EventResolutionWriteResult(
        UUID decisionId,
        EventResolutionOutcome outcome,
        Optional<UUID> resolvedEventId,
        Optional<UUID> assignmentId,
        Optional<Long> resultingMembershipVersion,
        boolean replayed) {

    public EventResolutionWriteResult {
        Objects.requireNonNull(decisionId, "decisionId must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        resolvedEventId = Objects.requireNonNull(resolvedEventId, "resolvedEventId must not be null");
        assignmentId = Objects.requireNonNull(assignmentId, "assignmentId must not be null");
        resultingMembershipVersion =
                Objects.requireNonNull(resultingMembershipVersion, "resultingMembershipVersion must not be null");
        var persistedResolution = outcome != EventResolutionOutcome.DEFER_AMBIGUOUS;
        if (persistedResolution != resolvedEventId.isPresent()
                || persistedResolution != assignmentId.isPresent()
                || persistedResolution != resultingMembershipVersion.isPresent()) {
            throw new IllegalArgumentException(
                    "attach/create require Event, assignment and membership version; defer forbids them");
        }
    }
}
