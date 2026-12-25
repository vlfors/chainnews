package dev.vlfors.chainnews.events.assignments;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Public read contract; consumers never read the events adapter tables directly. */
public interface CurrentEventAssignmentReader {
    Map<UUID, EventMentionAssignment> findCurrent(Collection<UUID> mentionIds);
}
