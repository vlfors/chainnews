package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/** One incomplete mention, identified by its index in the extractor output. */
public record RequiredRoleRepairRequest(int mentionIndex, EventType type, RequiredRoleCompleteness gaps) {

    public RequiredRoleRepairRequest {
        if (mentionIndex < 0) {
            throw new IllegalArgumentException("mentionIndex must not be negative");
        }
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(gaps, "gaps must not be null");
        if (gaps.complete()) {
            throw new IllegalArgumentException("repair request requires at least one gap");
        }
    }
}
