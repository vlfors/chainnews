package dev.vlfors.chainnews.events.internal.application.normalization;

import dev.vlfors.chainnews.events.internal.application.entity.EntityResolutionStatus;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record NormalizedEventArgument(
        int argumentIndex,
        EventArgumentRole role,
        String normalizedName,
        EntityResolutionStatus resolutionStatus,
        Optional<UUID> selectedEntityId) {
    public NormalizedEventArgument {
        if (argumentIndex < 0) {
            throw new IllegalArgumentException("argumentIndex must not be negative");
        }
        Objects.requireNonNull(role, "role must not be null");
        Objects.requireNonNull(normalizedName, "normalizedName must not be null");
        if (normalizedName.isBlank()) {
            throw new IllegalArgumentException("normalizedName must not be blank");
        }
        Objects.requireNonNull(resolutionStatus, "resolutionStatus must not be null");
        selectedEntityId = Objects.requireNonNull(selectedEntityId, "selectedEntityId must not be null");
    }
}
