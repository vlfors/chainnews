package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;
import java.util.UUID;

/** Confirmed canonical entity of an Event at an exact facts version. */
public record CausalEventEntity(UUID entityId, String entityPolicyKey, String role, boolean provisional) {
    public CausalEventEntity {
        Objects.requireNonNull(entityId, "entityId must not be null");
        Objects.requireNonNull(entityPolicyKey, "entityPolicyKey must not be null");
        Objects.requireNonNull(role, "role must not be null");
    }
}
