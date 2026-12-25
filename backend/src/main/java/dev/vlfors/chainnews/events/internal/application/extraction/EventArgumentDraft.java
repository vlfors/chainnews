package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Source-bound participant proposed by an extractor and its event role.
 */
public record EventArgumentDraft(EventArgumentRole role, String value, String segmentId, String rawRoleLabel) {
    public EventArgumentDraft(EventArgumentRole role, String value, String segmentId) {
        this(role, value, segmentId, role == null ? null : role.name());
    }

    public EventArgumentDraft {
        rawRoleLabel = rawRoleLabel == null && role != null ? role.name() : rawRoleLabel;
        rawRoleLabel = Objects.requireNonNull(rawRoleLabel, "rawRoleLabel must not be null")
                .strip();
        if (rawRoleLabel.isEmpty() || rawRoleLabel.length() > 128) {
            throw new IllegalArgumentException("rawRoleLabel must contain 1..128 characters");
        }
    }
}
