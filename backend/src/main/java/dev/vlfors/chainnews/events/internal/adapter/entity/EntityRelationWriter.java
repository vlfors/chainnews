package dev.vlfors.chainnews.events.internal.adapter.entity;

import java.util.UUID;

/** Idempotent registration of a typed relation between two existing entities (REL-31). */
interface EntityRelationWriter {

    String ISSUER_OF = "ISSUER_OF";
    String UNDERLYING_ASSET_OF = "UNDERLYING_ASSET_OF";
    String SUBSIDIARY_OF = "SUBSIDIARY_OF";

    void register(UUID fromEntityId, UUID toEntityId, String relationType);

    /** Idempotent typed identifier (REL-38); a different entity already owning it is left untouched. */
    default void registerIdentifier(UUID entityId, String scheme, String venue, String value) {}
}
