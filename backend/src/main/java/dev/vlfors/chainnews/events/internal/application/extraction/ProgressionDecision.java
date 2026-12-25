package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * A versioned application decision about the next step for a valid event
 * mention.
 */
public record ProgressionDecision(MentionDisposition disposition, String reason, String policyVersion) {
    public ProgressionDecision {
        Objects.requireNonNull(disposition, "disposition must not be null");
        reason = requireText(reason, "reason");
        policyVersion = requireText(policyVersion, "policyVersion");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
