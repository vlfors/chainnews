package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.UUID;

/** Compact batch observability contract; never contains rationale or evidence text. */
public record BatchSummary(
        UUID batchId,
        String batchFingerprint,
        ModelRoute route,
        String resourceVersions,
        int targets,
        int pairs,
        int completed,
        int skipped,
        int stale,
        int invalid,
        int failed,
        String status,
        UUID correlationId) {}
