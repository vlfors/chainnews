package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Verified participant and its role in an event mention.
 */
public record EventArgument(EventArgumentRole role, String value, EvidenceReference evidence, String rawRoleLabel) {

    public EventArgument(EventArgumentRole role, String value, EvidenceReference evidence) {
        this(role, value, evidence, role == null ? null : role.name());
    }

    public EventArgument {
        rawRoleLabel = rawRoleLabel == null && role != null ? role.name() : rawRoleLabel;
        rawRoleLabel = Objects.requireNonNull(rawRoleLabel, "rawRoleLabel must not be null")
                .strip();
        if (rawRoleLabel.isEmpty() || rawRoleLabel.length() > 128) {
            throw new IllegalArgumentException("rawRoleLabel must contain 1..128 characters");
        }
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("value must not be blank");
        }
        Objects.requireNonNull(evidence, "evidence must not be null");
        if (!evidence.text().contains(value)) {
            throw new IllegalArgumentException("value must occur verbatim in evidence");
        }
    }
}
