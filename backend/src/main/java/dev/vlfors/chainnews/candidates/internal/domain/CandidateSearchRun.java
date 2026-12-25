package dev.vlfors.chainnews.candidates.internal.domain;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record CandidateSearchRun(
        UUID runId,
        UUID targetEventId,
        long dirtyRevision,
        long targetFactsVersion,
        long targetMembershipVersion,
        long targetSnapshotVersion,
        Fingerprint targetFactsFingerprint,
        long configGeneration,
        CandidateSearchVersion searchVersion,
        Fingerprint configFingerprint,
        Fingerprint poolFingerprint,
        int poolSizeBefore,
        int poolSizeAfter,
        boolean poolTruncated,
        int selectedCount,
        int retainedNotSelectedCount,
        Map<String, Long> ineligibleCounts,
        Instant createdAt) {
    public CandidateSearchRun {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(targetEventId);
        Objects.requireNonNull(targetFactsFingerprint);
        Objects.requireNonNull(searchVersion);
        Objects.requireNonNull(configFingerprint);
        Objects.requireNonNull(poolFingerprint);
        Objects.requireNonNull(createdAt);
        if (dirtyRevision <= 0 || configGeneration <= 0 || targetFactsVersion <= 0)
            throw new IllegalArgumentException("run versions must be positive");
        if (poolSizeBefore < 0
                || poolSizeAfter < 0
                || poolSizeAfter > poolSizeBefore
                || selectedCount < 0
                || retainedNotSelectedCount < 0) {
            throw new IllegalArgumentException("invalid run counters");
        }
        ineligibleCounts = Map.copyOf(ineligibleCounts);
    }
}
