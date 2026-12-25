package dev.vlfors.chainnews.events.internal.application.port;

import java.util.Collection;
import java.util.UUID;

/**
 * Recomputes, in the caller's transaction, every Event-level relation-claim link that touches the
 * given Events. Callers invoke it after their last write to {@code events} rows, so the refresh
 * lock is always taken after Event row locks.
 */
public interface EventRelationClaimLinkRefresher {

    EventRelationClaimLinkRefresher NONE = (eventIds, correlationId, causationId) -> {};

    void refresh(Collection<UUID> eventIds, UUID correlationId, UUID causationId);

    /**
     * Same derivation as {@link #refresh}, and also the resolved counterpart of {@code mentionId}
     * when a new mention is deferred and has no event id of its own.
     */
    default void refreshAfterResolution(
            UUID mentionId, Collection<UUID> eventIds, UUID correlationId, UUID causationId) {
        refresh(eventIds, correlationId, causationId);
    }
}
