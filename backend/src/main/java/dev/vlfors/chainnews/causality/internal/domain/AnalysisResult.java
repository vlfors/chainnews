package dev.vlfors.chainnews.causality.internal.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable completed analysis of one candidate pair. Never accepted, verified or turned
 * into a relation; corrections create a new result. Contract v2 carries the pre-registered
 * {@code hypothesisId} and the exact immutable Event facts and evidence catalog the result used.
 */
public record AnalysisResult(
        UUID analysisId,
        UUID batchId,
        UUID groupId,
        UUID candidateId,
        long candidateLifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        EventVersions source,
        EventVersions target,
        String analysisVersion,
        String temporalPolicyVersion,
        String groupInputFingerprint,
        String inputFingerprint,
        String contextFingerprint,
        String batchFingerprint,
        TemporalAssessment temporal,
        CausalAssessment assessment,
        QualityStatus qualityStatus,
        AnalyzerMetadata analyzer,
        UUID reusedFromAnalysisId,
        Instant startedAt,
        Instant completedAt,
        UUID correlationId,
        UUID causationId,
        int contractVersion,
        UUID hypothesisId,
        EventFacts sourceFacts,
        EventFacts targetFacts,
        List<EvidenceItem> evidenceCatalog,
        List<RetrievedMechanism> retrievedMechanisms) {
    public static final int CONTRACT_VERSION = 2;
    public static final String RELATION_FAMILY = "INFLUENCE";

    public enum QualityStatus {
        PASSED,
        DEGRADED,
        DETERMINISTIC
    }

    public AnalysisResult {
        Objects.requireNonNull(analysisId, "analysisId must not be null");
        Objects.requireNonNull(candidateId, "candidateId must not be null");
        if (candidateLifecycleVersion <= 0) throw new IllegalArgumentException("lifecycle version must be positive");
        CausalFingerprint.require(evaluationFingerprint, "evaluationFingerprint");
        if (sourceEventId.equals(targetEventId)) throw new IllegalArgumentException("source equals target");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(target, "target must not be null");
        CausalFingerprint.require(groupInputFingerprint, "groupInputFingerprint");
        CausalFingerprint.require(inputFingerprint, "inputFingerprint");
        Objects.requireNonNull(temporal, "temporal must not be null");
        Objects.requireNonNull(assessment, "assessment must not be null");
        Objects.requireNonNull(qualityStatus, "qualityStatus must not be null");
        Objects.requireNonNull(analyzer, "analyzer must not be null");
        Objects.requireNonNull(completedAt, "completedAt must not be null");
        if (contractVersion != CONTRACT_VERSION) throw new IllegalArgumentException("unsupported contract version");
        Objects.requireNonNull(hypothesisId, "hypothesisId must not be null");
        Objects.requireNonNull(sourceFacts, "sourceFacts must not be null");
        Objects.requireNonNull(targetFacts, "targetFacts must not be null");
        if (!sourceFacts.eventId().equals(sourceEventId)
                || !targetFacts.eventId().equals(targetEventId)) {
            throw new IllegalArgumentException("facts do not belong to the pair");
        }
        evidenceCatalog = List.copyOf(evidenceCatalog);
        retrievedMechanisms = List.copyOf(retrievedMechanisms == null ? List.of() : retrievedMechanisms);
    }

    /** Exact facts/evidence versions an analysis used. */
    /**
     * Model-material identity. Discovery rank, quota and evaluation fingerprints remain audit/fencing keys and do
     * not force another paid call when the actual facts, evidence, temporal input and model contract are identical.
     */
    public String pairFingerprint() {
        return pairFingerprintV2(
                evaluationFingerprint,
                sourceFacts == null ? null : sourceFacts.factsFingerprint(),
                targetFacts == null ? null : targetFacts.factsFingerprint(),
                temporal == null ? null : temporal.canonical(),
                evidenceCatalog,
                analysisVersion,
                analyzer == null ? null : analyzer.analyzerVersion(),
                analyzer == null ? null : analyzer.promptVersion(),
                analyzer == null ? null : analyzer.schemaVersion(),
                temporalPolicyVersion);
    }

    /** Canonical v2 pair identity; kept in the domain so persisted results have no application dependency. */
    public static String pairFingerprintV2(
            String evaluationFingerprint,
            String sourceFactsFingerprint,
            String targetFactsFingerprint,
            String temporalCanonical,
            List<EvidenceItem> evidence,
            String analysisVersion,
            String modelVersion,
            String promptVersion,
            String schemaVersion,
            String policyVersion) {
        var catalog = evidence.stream()
                .map(item -> item.eventId() + ":" + item.evidenceId() + ":" + item.provenanceFingerprint() + ":"
                        + (item.claim() == null ? "MENTION" : item.claim().canonical()))
                .sorted()
                .toList();
        return CausalFingerprint.sha256(String.join(
                "|",
                "pair-material-v3",
                key(sourceFactsFingerprint),
                key(targetFactsFingerprint),
                key(temporalCanonical),
                String.join(",", catalog),
                key(analysisVersion),
                key(modelVersion),
                key(promptVersion),
                key(schemaVersion),
                key(policyVersion)));
    }

    /** @deprecated Reproduces pair-input-v1. Use {@link #pairFingerprintV2} for new analyses. */
    @Deprecated
    public static String pairFingerprint(
            String evaluationFingerprint,
            String sourceFacts,
            String sourceEvidence,
            String targetFacts,
            String targetEvidence,
            String temporal,
            String analysisVersion,
            String analyzer) {
        return CausalFingerprint.sha256(String.join(
                "|",
                "pair-input-v1",
                String.valueOf(evaluationFingerprint),
                orDash(sourceFacts),
                orDash(sourceEvidence),
                orDash(targetFacts),
                orDash(targetEvidence),
                orDash(temporal),
                String.valueOf(analysisVersion),
                orDash(analyzer)));
    }

    private static String orDash(String value) {
        return value == null ? "-" : value;
    }

    private static String key(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    public record EventVersions(
            long factsVersion,
            long requestedMembershipVersion,
            long membershipVersion,
            String evidenceSetFingerprint,
            boolean evidenceBaseline) {}

    /** Exact pair-local retrieval context shown to the model. It is a review input, never a causal verdict. */
    public record RetrievedMechanism(List<UUID> intermediateEventIds, List<String> evidenceIds, int retrievalRank) {
        public RetrievedMechanism {
            intermediateEventIds = List.copyOf(intermediateEventIds == null ? List.of() : intermediateEventIds);
            evidenceIds = List.copyOf(evidenceIds == null ? List.of() : evidenceIds);
            if (intermediateEventIds.isEmpty()
                    || intermediateEventIds.size() > 3
                    || intermediateEventIds.stream().distinct().count() != intermediateEventIds.size()
                    || retrievalRank <= 0) {
                throw new IllegalArgumentException("invalid retrieved mechanism");
            }
        }
    }

    /** Versions of every resource that produced the assessment; route is metadata, not identity. */
    public record AnalyzerMetadata(
            String analyzerVersion,
            String promptVersion,
            String schemaVersion,
            String route,
            String provider,
            String model) {}
}
