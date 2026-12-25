package dev.vlfors.chainnews.events.internal.application.port;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * REL-66 (simplified incremental reconciliation): an Event is provisional when it was created only because nothing
 * matched at that time. This includes grounded but still-unclassified mentions: their first open label must not
 * freeze a duplicate identity before a semantically equivalent mention appears. Members may later move into an
 * Event that arrived afterwards, but only through the ordinary hard-conflict verifier.
 */
public interface ProvisionalEventReader {
    /** Active members of {@code eventId} when it is provisional and has at most {@code maxMembers}; else empty. */
    List<UUID> provisionalMembers(UUID eventId, int maxMembers);

    /** The Event the mention is currently assigned to. */
    Optional<UUID> activeEventOf(UUID mentionId);
}
