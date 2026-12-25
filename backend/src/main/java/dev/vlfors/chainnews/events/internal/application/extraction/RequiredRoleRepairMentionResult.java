package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Audit of the repair for one incomplete mention.
 *
 * <p>{@code remaining} is the completeness check repeated after the merge; a
 * returned role alone never counts as a successful repair.</p>
 */
public record RequiredRoleRepairMentionResult(
        int mentionIndex,
        EventType type,
        RequiredRoleCompleteness requested,
        RequiredRoleRepairStatus status,
        int acceptedArguments,
        String rejectionReason,
        RequiredRoleCompleteness remaining) {

    public RequiredRoleRepairMentionResult {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(requested, "requested must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(remaining, "remaining must not be null");
        if (status == RequiredRoleRepairStatus.NOT_REQUIRED) {
            throw new IllegalArgumentException("a requested mention cannot be NOT_REQUIRED");
        }
        if (acceptedArguments < 0) {
            throw new IllegalArgumentException("acceptedArguments must not be negative");
        }
        if ((status == RequiredRoleRepairStatus.APPLIED) != (acceptedArguments > 0)) {
            throw new IllegalArgumentException("APPLIED requires accepted arguments and vice versa");
        }
    }

    static RequiredRoleRepairMentionResult unchanged(
            RequiredRoleRepairRequest request, RequiredRoleRepairStatus status, String reason) {
        return new RequiredRoleRepairMentionResult(
                request.mentionIndex(), request.type(), request.gaps(), status, 0, reason, request.gaps());
    }
}
