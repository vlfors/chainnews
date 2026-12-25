package dev.vlfors.chainnews.events.internal.application.resolution.decision;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Deterministic resolution decision; persistence is a separate transaction. */
public record EventResolutionDecision(
        EventResolutionOutcome outcome,
        Optional<UUID> selectedEventId,
        ResolutionDecisionReason reason,
        String policyVersion) {

    public EventResolutionDecision {
        Objects.requireNonNull(outcome, "outcome must not be null");
        selectedEventId = Objects.requireNonNull(selectedEventId, "selectedEventId must not be null");
        Objects.requireNonNull(reason, "reason must not be null");
        policyVersion = requireText(policyVersion);
        if (reason.expectedOutcome() != outcome) {
            throw new IllegalArgumentException(reason + " requires outcome " + reason.expectedOutcome());
        }
        if (outcome == EventResolutionOutcome.ATTACH_EXISTING && selectedEventId.isEmpty()) {
            throw new IllegalArgumentException("ATTACH_EXISTING requires selectedEventId");
        }
        if (outcome != EventResolutionOutcome.ATTACH_EXISTING && selectedEventId.isPresent()) {
            throw new IllegalArgumentException(outcome + " must not have selectedEventId");
        }
    }

    private static String requireText(String value) {
        Objects.requireNonNull(value, "policyVersion must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("policyVersion must not be blank");
        }
        return normalized;
    }
}
