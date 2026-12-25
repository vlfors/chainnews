package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.UUID;

/**
 * Untrusted comparative judgement inside one target-group. It references only the group's
 * own candidates and is neither a Candidate Search rank nor an acceptance decision.
 */
public record GroupResult(
        List<UUID> comparativeOrder,
        List<UUID> competingCauses,
        List<List<UUID>> jointInfluenceSets,
        List<String> uncertainties) {
    public GroupResult {
        comparativeOrder = List.copyOf(comparativeOrder);
        competingCauses = List.copyOf(competingCauses);
        jointInfluenceSets = jointInfluenceSets.stream().map(List::copyOf).toList();
        uncertainties = List.copyOf(uncertainties);
    }

    public static GroupResult empty() {
        return new GroupResult(List.of(), List.of(), List.of(), List.of());
    }
}
