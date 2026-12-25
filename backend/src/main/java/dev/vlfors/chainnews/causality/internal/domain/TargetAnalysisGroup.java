package dev.vlfors.chainnews.causality.internal.domain;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Complete selected set of one target generation, identified by
 * {@code (targetEventId, runId, selectedSetFingerprint)}. Pairs are ordered by rank, then candidate.
 */
public record TargetAnalysisGroup(
        UUID groupId,
        UUID targetEventId,
        UUID runId,
        long targetGeneration,
        String selectedSetFingerprint,
        long targetFactsVersion,
        long targetMembershipVersion,
        List<GroupPair> pairs,
        UUID correlationId,
        UUID causationId) {
    public static final Comparator<GroupPair> PAIR_ORDER = Comparator.comparingInt(GroupPair::rank)
            .thenComparing(pair -> pair.candidateId().toString());

    public TargetAnalysisGroup {
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        Objects.requireNonNull(runId, "runId must not be null");
        CausalFingerprint.require(selectedSetFingerprint, "selectedSetFingerprint");
        if (targetGeneration <= 0 || targetFactsVersion <= 0 || targetMembershipVersion < 0) {
            throw new IllegalArgumentException("invalid target group versions");
        }
        pairs = List.copyOf(pairs).stream().sorted(PAIR_ORDER).toList();
        var candidates = new HashSet<UUID>();
        var sources = new HashSet<UUID>();
        for (var pair : pairs) {
            if (!candidates.add(pair.candidateId()) || !sources.add(pair.sourceEventId())) {
                throw new IllegalArgumentException("a target group contains each candidate and source once");
            }
            if (pair.sourceEventId().equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        }
        var expected = idOf(targetEventId, runId, selectedSetFingerprint);
        if (groupId == null) groupId = expected;
        if (!groupId.equals(expected)) throw new IllegalArgumentException("groupId does not match group identity");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(causationId, "causationId must not be null");
    }

    public static UUID idOf(UUID targetEventId, UUID runId, String selectedSetFingerprint) {
        return UUID.nameUUIDFromBytes(
                ("causal-target-group-v1|" + targetEventId + "|" + runId + "|" + selectedSetFingerprint)
                        .getBytes(StandardCharsets.UTF_8));
    }

    /** Deterministic chunks of at most {@code maxPairs} pairs in pair order; one chunk when it fits. */
    public List<TargetGroupChunk> chunks(int maxPairs) {
        if (maxPairs <= 0) throw new IllegalArgumentException("maxPairs must be positive");
        if (pairs.size() <= maxPairs) return List.of(new TargetGroupChunk(this, 0, 1, pairs));
        var count = (pairs.size() + maxPairs - 1) / maxPairs;
        var result = new ArrayList<TargetGroupChunk>(count);
        for (int index = 0; index < count; index++) {
            result.add(new TargetGroupChunk(
                    this,
                    index,
                    count,
                    pairs.subList(index * maxPairs, Math.min(pairs.size(), (index + 1) * maxPairs))));
        }
        return List.copyOf(result);
    }
}
