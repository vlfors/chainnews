package dev.vlfors.chainnews.events.internal.application.resolution;

import java.util.UUID;

/** Signals incomplete canonical evidence for a retrieved Event candidate. */
public final class CanonicalEventSnapshotNotFoundException extends RuntimeException {

    public CanonicalEventSnapshotNotFoundException(UUID eventId) {
        super("Canonical Event snapshot not found: " + eventId);
    }
}
