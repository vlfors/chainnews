package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.Objects;
import java.util.UUID;

public record EntityNameVariant(
        UUID entityId,
        CanonicalEntityType entityType,
        String canonicalName,
        String normalizedName,
        EntityNameMatchKind matchKind) {
    public EntityNameVariant {
        Objects.requireNonNull(entityId, "entityId must not be null");
        Objects.requireNonNull(entityType, "entityType must not be null");
        canonicalName = requireText(canonicalName, "canonicalName");
        normalizedName = requireText(normalizedName, "normalizedName");
        Objects.requireNonNull(matchKind, "matchKind must not be null");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var stripped = value.strip();
        if (stripped.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return stripped;
    }
}
