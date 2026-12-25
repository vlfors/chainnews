package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.entity.CanonicalEntityType;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameVariant;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EntityResolutionStore {

    Optional<MentionEntityResolutionBatch> findCompleted(UUID mentionId, String algorithmVersion);

    List<EntityNameVariant> findExactNameVariants(String normalizedName);

    List<EntityNameVariant> findConfirmedNameVariants(int limit);

    /**
     * Canonical entities owning an identifier (REL-38); {@code venue} null matches every venue, so the same ticker
     * on two venues yields two variants. Stores without identifiers return none.
     */
    default List<EntityNameVariant> findIdentifierVariants(String scheme, String venue, String value) {
        return List.of();
    }

    /**
     * The provisional entity of this type owning one of {@code normalizedNames} (REL-42): the exact name
     * ({@code normalizedNames.getFirst()}) wins, otherwise the earliest created. Stores without it return none.
     */
    default Optional<UUID> findProvisionalByNames(CanonicalEntityType type, List<String> normalizedNames) {
        return Optional.empty();
    }

    UUID getOrCreateProvisional(
            UUID requestedId, CanonicalEntityType entityType, String sourceName, String normalizedName);

    void save(MentionEntityResolutionBatch batch);
}
