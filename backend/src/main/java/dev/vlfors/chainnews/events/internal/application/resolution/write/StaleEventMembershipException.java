package dev.vlfors.chainnews.events.internal.application.resolution.write;

import java.util.UUID;

/** Retryable optimistic-lock failure during ATTACH_EXISTING persistence. */
public final class StaleEventMembershipException extends RuntimeException {

    public StaleEventMembershipException(UUID eventId, long expectedVersion) {
        super("Event membership changed before attach: " + eventId + ", expected version " + expectedVersion);
    }
}
