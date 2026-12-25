package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record EntityResolutionCandidate(
        UUID entityId,
        CanonicalEntityType entityType,
        String canonicalName,
        double confidence,
        EntityNameMatchKind matchKind,
        List<EntityResolutionReason> reasonCodes) {
    public EntityResolutionCandidate {
        Objects.requireNonNull(entityId, "entityId must not be null");
        Objects.requireNonNull(entityType, "entityType must not be null");
        Objects.requireNonNull(canonicalName, "canonicalName must not be null");
        if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence must be finite and between 0 and 1");
        }
        Objects.requireNonNull(matchKind, "matchKind must not be null");
        reasonCodes = List.copyOf(Objects.requireNonNull(reasonCodes, "reasonCodes must not be null"));
    }
}
