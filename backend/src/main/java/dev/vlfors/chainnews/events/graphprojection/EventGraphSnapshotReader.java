package dev.vlfors.chainnews.events.graphprojection;

import java.util.Optional;
import java.util.UUID;

/** Exact/current snapshot lookup for online projection. */
public interface EventGraphSnapshotReader {
    Optional<EventGraphSnapshot> findLatest(UUID eventId);

    Optional<EventGraphSnapshot> findVersion(UUID eventId, long snapshotVersion);
}
