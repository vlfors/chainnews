package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.AnalysisResult;
import dev.vlfors.chainnews.causality.internal.domain.EvidenceItem;

import java.util.Collection;
import java.util.Objects;

/**
 * Versioned identity of a pair-model question.  It intentionally contains no group/chunk/rank
 * information: a new neighbour must not invalidate an otherwise identical pair analysis.
 */
public final class PairAnalysisKeyV2 {
    public static final String VERSION = "pair-material-v3";

    private PairAnalysisKeyV2() {}

    public static String of(
            String evaluationFingerprint,
            String sourceFactsFingerprint,
            String targetFactsFingerprint,
            String temporalCanonical,
            Collection<EvidenceItem> evidence,
            String analysisVersion,
            String modelVersion,
            String promptVersion,
            String schemaVersion,
            String policyVersion) {
        Objects.requireNonNull(evidence, "evidence must not be null");
        return AnalysisResult.pairFingerprintV2(
                evaluationFingerprint,
                sourceFactsFingerprint,
                targetFactsFingerprint,
                temporalCanonical,
                evidence.stream().toList(),
                analysisVersion,
                modelVersion,
                promptVersion,
                schemaVersion,
                policyVersion);
    }
}
