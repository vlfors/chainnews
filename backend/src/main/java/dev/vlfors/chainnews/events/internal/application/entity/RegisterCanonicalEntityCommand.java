package dev.vlfors.chainnews.events.internal.application.entity;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record RegisterCanonicalEntityCommand(
        UUID requestedEntityId, CanonicalEntityType entityType, String canonicalName, Set<String> confirmedAliases) {
    public RegisterCanonicalEntityCommand {
        Objects.requireNonNull(requestedEntityId, "requestedEntityId must not be null");
        Objects.requireNonNull(entityType, "entityType must not be null");
        Objects.requireNonNull(canonicalName, "canonicalName must not be null");
        if (canonicalName.isBlank()) {
            throw new IllegalArgumentException("canonicalName must not be blank");
        }
        confirmedAliases = Set.copyOf(Objects.requireNonNull(confirmedAliases, "confirmedAliases must not be null"));
    }
}
