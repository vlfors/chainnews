package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * REL-71: sources with no stated interval enter under their own quota. Observation time is not
 * used to order them, and they are not mixed into the normal temporal window.
 */
final class UnknownTimeSources {
    static final String REASON = "UNKNOWN_TIME";

    private UnknownTimeSources() {}

    static List<CandidateEventFacts> select(List<CandidateEventFacts> found, Set<UUID> alreadySelected, int quota) {
        if (quota <= 0 || found.isEmpty()) return List.of();
        var selected = new ArrayList<CandidateEventFacts>();
        for (var source : found) {
            if (selected.size() == quota) break;
            if (alreadySelected.contains(source.eventId())) continue;
            if (!source.unknownTimeEvidence()) continue;
            selected.add(source);
        }
        return List.copyOf(selected);
    }

    static boolean admits(UUID sourceId, Set<UUID> alreadySelected, int admitted, int quota, boolean unknownTime) {
        return unknownTime && quota > 0 && admitted < quota && !alreadySelected.contains(sourceId);
    }
}
