package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;

/** A whole target-group ({@code chunkCount == 1}) or one deterministic chunk of an oversized group. */
public record TargetGroupChunk(TargetAnalysisGroup group, int chunkIndex, int chunkCount, List<GroupPair> pairs) {
    public TargetGroupChunk {
        Objects.requireNonNull(group, "group must not be null");
        if (chunkCount <= 0 || chunkIndex < 0 || chunkIndex >= chunkCount) throw new IllegalArgumentException("chunk");
        pairs = List.copyOf(pairs);
        if (!group.pairs().containsAll(pairs)) throw new IllegalArgumentException("chunk pairs must belong to group");
    }

    public String key() {
        return group.groupId() + "#" + chunkIndex + "/" + chunkCount;
    }
}
