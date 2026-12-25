package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.CausalAssessment;
import dev.vlfors.chainnews.causality.internal.domain.GroupResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Outcome of processing, applied atomically together with the outbox. */
public record BatchCommit(UUID batchId, String batchExecutionStatus, int maxPairRedrives, List<GroupCommit> groups) {
    public BatchCommit {
        groups = List.copyOf(groups);
    }

    public record GroupCommit(
            UUID groupId,
            UUID targetEventId,
            long targetGeneration,
            List<AnalysisResult> results,
            Map<UUID, String> stale,
            Map<UUID, String> failed,
            Map<UUID, Redrive> redrive,
            GroupResult groupResult,
            String groupInputFingerprint,
            String groupErrorCode) {
        public GroupCommit {
            results = List.copyOf(results);
            stale = Map.copyOf(stale);
            failed = Map.copyOf(failed);
            redrive = Map.copyOf(redrive);
        }
    }

    /** Next attempt of a pair: semantic re-drive keeps the route, quality escalation moves to PREMIUM. */
    public record Redrive(
            ModelRoute route, boolean countsAgainstLimit, List<String> hints, CausalAssessment standardDraft) {
        public Redrive {
            hints = List.copyOf(hints);
        }
    }
}
