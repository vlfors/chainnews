package dev.vlfors.chainnews.events.candidatefacts;

import java.util.Objects;
import java.util.UUID;

/**
 * One entity of an Event as seen by candidate search. {@code anchorGroupKey} (optional, REL-31) is shared by
 * entities linked through typed catalog relations — an issuer and its security, a fund and its underlying asset —
 * so search can pair them without merging their identities; {@code null} when the entity has no such relation.
 * Messages produced before REL-31 carry no key and stay valid.
 */
public record CandidateEventEntity(
        UUID entityId,
        String entityPolicyKey,
        int entityKeyVersion,
        String role,
        boolean provisional,
        String anchorGroupKey) {
    public CandidateEventEntity(
            UUID entityId, String entityPolicyKey, int entityKeyVersion, String role, boolean provisional) {
        this(entityId, entityPolicyKey, entityKeyVersion, role, provisional, null);
    }

    public CandidateEventEntity {
        anchorGroupKey = anchorGroupKey == null || anchorGroupKey.isBlank() ? null : anchorGroupKey.strip();
        Objects.requireNonNull(entityId, "entityId must not be null");
        entityPolicyKey = requireText(entityPolicyKey, "entityPolicyKey");
        if (entityKeyVersion <= 0) {
            throw new IllegalArgumentException("entityKeyVersion must be positive");
        }
        role = requireText(role, "role");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var result = value.strip();
        if (result.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return result;
    }
}
