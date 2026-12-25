package dev.vlfors.chainnews.candidates.internal.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record CausalCandidate(
        UUID candidateId,
        UUID sourceEventId,
        UUID targetEventId,
        CandidateSearchVersion searchVersion,
        CandidateStatus status,
        Fingerprint activeEvaluationFingerprint,
        long lifecycleVersion,
        Instant activatedAt,
        Instant staleAt) {
    public CausalCandidate {
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("self candidate is forbidden");
        Objects.requireNonNull(searchVersion, "searchVersion must not be null");
        Objects.requireNonNull(status, "status must not be null");
        if (lifecycleVersion <= 0) throw new IllegalArgumentException("lifecycleVersion must be positive");
        if (status == CandidateStatus.ACTIVE
                && (activeEvaluationFingerprint == null || activatedAt == null || staleAt != null)) {
            throw new IllegalArgumentException("ACTIVE candidate has invalid lifecycle shape");
        }
        if (status == CandidateStatus.STALE && (activeEvaluationFingerprint != null || staleAt == null)) {
            throw new IllegalArgumentException("STALE candidate has invalid lifecycle shape");
        }
    }
}
