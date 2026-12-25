package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Leased current group revision with the work state of its still pending pairs. */
public record ClaimedGroup(
        TargetAnalysisGroup group,
        GroupOrigin origin,
        Instant readyAt,
        int attempts,
        Map<UUID, PairWork> pendingPairs) {
    public ClaimedGroup {
        pendingPairs = Map.copyOf(pendingPairs);
    }

    /**
     * Pending pair with its persistent hypothesis binding: route of the next attempt, re-drive count,
     * quality hints and escalated standard draft. Pairs without a binding are never handed out.
     */
    public record PairWork(
            UUID candidateId,
            UUID hypothesisId,
            ModelRoute route,
            int redriveCount,
            List<String> qualityHints,
            CausalAssessment standardDraft) {
        public PairWork {
            Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
            qualityHints = List.copyOf(qualityHints);
        }
    }
}
