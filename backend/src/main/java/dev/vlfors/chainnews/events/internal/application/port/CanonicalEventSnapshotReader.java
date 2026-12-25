package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.resolution.verification.CanonicalEventSnapshot;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Loads one consistent set of canonical Event constraints for verification.
 */
public interface CanonicalEventSnapshotReader {

    Map<UUID, CanonicalEventSnapshot> findAllById(Collection<UUID> eventIds);
}
