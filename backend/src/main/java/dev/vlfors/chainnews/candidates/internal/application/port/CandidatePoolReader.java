package dev.vlfors.chainnews.candidates.internal.application.port;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public interface CandidatePoolReader {
    /**
     * Sources sharing the anchor entity or, when {@code anchorGroupKey} is not null, any entity of its anchor group
     * (issuer ↔ security, fund ↔ underlying asset; REL-31).
     */
    List<CandidateEventFacts> findSources(
            CandidateEventFacts target, UUID anchorEntityId, String anchorGroupKey, int limit);

    /**
     * Sources sharing a provisional anchor entity (REL-37): the same entity row, which is provisional in both
     * events. Readers that cannot search provisional anchors return none.
     */
    default List<CandidateEventFacts> findSourcesByProvisionalAnchor(
            CandidateEventFacts target, UUID anchorEntityId, int limit) {
        return List.of();
    }

    /**
     * Confirmed entities among {@code entityIds} that anchor at least {@code threshold} projected events (REL-36
     * hubs). The default reports none, for readers without fan-out data.
     */
    default Set<UUID> highFanOutEntities(Collection<UUID> entityIds, int threshold) {
        return Set.of();
    }

    /**
     * REL-45: every source event sharing the anchor (as {@link #findSources} / {@link #findSourcesByProvisionalAnchor}
     * match it, without the per-anchor limit), counted once by the first SQL prefilter it fails, or {@code PASSED}.
     * Diagnostic only; readers without this data report none.
     */
    /**
     * REL-71: sources that share the anchor and have no stated interval. Not filtered by the temporal window.
     * The default reports none.
     */
    default List<CandidateEventFacts> findUnknownTimeSources(
            CandidateEventFacts target, UUID anchorEntityId, String anchorGroupKey, int limit) {
        return List.of();
    }

    default Map<String, Long> funnel(
            CandidateEventFacts target, UUID anchorEntityId, String anchorGroupKey, boolean provisionalAnchor) {
        return Map.of();
    }

    default List<CandidateEventFacts> findSources(CandidateEventFacts target, UUID anchorEntityId, int limit) {
        return findSources(target, anchorEntityId, null, limit);
    }
}
