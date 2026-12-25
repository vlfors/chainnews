package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.internal.application.analysis.BatchAttempt;
import dev.vlfors.chainnews.causality.internal.application.analysis.BatchCommit;
import dev.vlfors.chainnews.causality.internal.application.analysis.ClaimedGroup;
import dev.vlfors.chainnews.causality.internal.application.analysis.GroupOrigin;
import dev.vlfors.chainnews.causality.internal.application.analysis.HypothesisBinding;
import dev.vlfors.chainnews.causality.internal.application.analysis.LifecycleChange;
import dev.vlfors.chainnews.causality.internal.application.analysis.PreparedBatch;
import dev.vlfors.chainnews.causality.internal.application.analysis.EventVersionKey;
import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.TargetAnalysisGroup;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Durable inbox, target-group work state, immutable batches/attempts/results and cache. */
public interface CausalAnalysisStore {
    enum ManifestOutcome {
        REGISTERED,
        DUPLICATE,
        SUPERSEDED
    }

    enum LifecycleOutcome {
        APPLIED,
        DUPLICATE,
        STALE
    }

    enum BindingOutcome {
        REGISTERED,
        DUPLICATE
    }

    ManifestOutcome registerManifest(TargetAnalysisGroup group, GroupOrigin origin, UUID messageId, Instant now);

    LifecycleOutcome registerLifecycle(LifecycleChange change, UUID messageId, Instant now);

    /** Stores the immutable hypothesis binding; another hypothesis for the same key is a contract error. */
    BindingOutcome registerBinding(HypothesisBinding binding, UUID messageId, Instant now);

    boolean bootstrapCompleted();

    void markBootstrapCompleted(Instant now);

    /**
     * Leases ready, current groups; a group waits for more work up to its origin's wait bound. Only
     * pairs with a persistent hypothesis binding are handed out.
     */
    List<ClaimedGroup> claimReady(
            int window,
            int minimumGroupsWithoutWait,
            Duration onlineWait,
            Duration backfillWait,
            Duration lease,
            Instant now);

    /** Current, admissible directed pairs handled by the open-hypothesis flow. */
    default Set<CausalAnalysisContextProvider.Pair> openOwnedPairs(
            Collection<CausalAnalysisContextProvider.Pair> pairs) {
        return Set.of();
    }

    /**
     * Bounded two- to four-leg paths present in active grounded claim/proposition links or in the current
     * retained discovery projection. A two-leg fact path may contain one synthesized missing discovery leg.
     * Active selected candidates remain a compatibility source. The path is retrieval context only: neither
     * a leg nor the end-to-end pair is thereby accepted as causal.
     */
    default List<MechanismBridge> findMechanismBridges(List<MechanismRequest> requests) {
        return List.of();
    }

    record MechanismRequest(EventVersionKey source, EventVersionKey target) {}

    record MechanismBridge(
            MechanismRequest request, List<EventVersionKey> intermediates, List<UUID> candidateIds, int retrievalRank) {
        public MechanismBridge {
            intermediates = List.copyOf(intermediates);
            candidateIds = List.copyOf(candidateIds);
            if (intermediates.isEmpty()
                    || intermediates.size() > 3
                    || candidateIds.size() != intermediates.size() + 1) {
                throw new IllegalArgumentException("a mechanism bridge must contain two to four legs");
            }
            if (retrievalRank <= 0) throw new IllegalArgumentException("retrievalRank must be positive");
        }

        public MechanismBridge(
                MechanismRequest request,
                EventVersionKey intermediate,
                UUID firstCandidateId,
                UUID secondCandidateId,
                int retrievalRank) {
            this(request, List.of(intermediate), List.of(firstCandidateId, secondCandidateId), retrievalRank);
        }

        public EventVersionKey intermediate() {
            return intermediates.getFirst();
        }

        public UUID firstCandidateId() {
            return candidateIds.getFirst();
        }

        public UUID secondCandidateId() {
            return candidateIds.get(1);
        }
    }

    /** Results of a completed group input keyed by {@code sourceEventId|evaluationFingerprint}. */
    Map<String, AnalysisResult> cachedResults(String groupInputFingerprint);

    /** REL-63: the latest PASSED analysis of this candidate with exactly this pair fingerprint, if any. */
    default Optional<AnalysisResult> latestPairAnalysis(UUID candidateId, String pairFingerprint) {
        return Optional.empty();
    }

    void saveBatch(PreparedBatch batch, Instant now);

    void recordAttempt(BatchAttempt attempt);

    /** Applies group outcomes with per-pair fencing and returns results whose completion must be published. */
    List<AnalysisResult> commit(BatchCommit commit, Instant now);

    /** Clears the lease; counted retries back off and turn terminal after the configured attempts. */
    void release(UUID groupId, Instant availableAt, String errorCode, boolean countAttempt, int maxAttempts);

    /** Marks indivisible chunk pairs that cannot fit a paid quota without treating them as technical failures. */
    void budgetBlock(UUID groupId, Set<UUID> candidateIds, String reason);

    /**
     * Operator redrive: FAILED groups that are still the latest generation of their target become READY with a
     * fresh attempt budget, and their FAILED pairs become PENDING. COMPLETED and STALE pairs are untouched.
     *
     * @param groupId one group, or {@code null} for the oldest {@code limit} failed groups
     * @return number of groups requeued
     */
    int redriveFailedGroups(UUID groupId, Instant now, int limit);

    int deleteTechnicalPayloadBefore(Instant cutoff);
}
