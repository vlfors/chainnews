package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;

import java.util.Map;
import java.util.UUID;

public interface CanonicalEntityRegistry {

    UUID register(
            UUID requestedId,
            CanonicalEntityType entityType,
            String canonicalName,
            String normalizedCanonicalName,
            Map<String, String> confirmedAliases);
}
