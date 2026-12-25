package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.CausalFingerprint;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable pre-assessment binding of one candidate evaluation to a persistent hypothesis,
 * keyed by {@code (candidateId, lifecycleVersion, evaluationFingerprint)}. {@code targetGeneration}
 * is the first generation that registered it and fences readiness: older groups cannot use it.
 */
public record HypothesisBinding(
        UUID hypothesisId,
        UUID candidateId,
        long lifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        String relationFamily,
        String discoveryFingerprint) {
    public HypothesisBinding {
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        CausalFingerprint.require(evaluationFingerprint, "evaluationFingerprint");
        Objects.requireNonNull(runId, "runId must not be null");
        Objects.requireNonNull(sourceEventId, "sourceEventId must not be null");
        Objects.requireNonNull(targetEventId, "targetEventId must not be null");
        if (lifecycleVersion <= 0 || targetGeneration <= 0)
            throw new IllegalArgumentException("invalid binding versions");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        if (!AnalysisResult.RELATION_FAMILY.equals(relationFamily)) {
            throw new IllegalArgumentException("unsupported relation family");
        }
        CausalFingerprint.require(discoveryFingerprint, "discoveryFingerprint");
    }
}
