package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.ActiveAssignmentSnapshot;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Reads active assignments for mention hits in one consistent snapshot.
 *
 * <p><strong>Concurrency practice seam:</strong> the future adapter should read
 * all requested assignments in one query/transaction. It must not assemble a
 * snapshot through independent per-mention queries.</p>
 */
public interface ActiveEventAssignmentReader {

    Map<UUID, ActiveAssignmentSnapshot> findActiveForMentions(Collection<UUID> mentionIds);
}
