package dev.vlfors.chainnews.causality.analysisresults;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Immutable, untrusted analysis detail. Classification values are strings so that a consumer can
 * recognise values it does not support instead of failing to read them. A result of an older
 * contract ({@code contractVersion != 2}) carries only its header; it is never promoted.
 */
public record CausalAnalysisDetail(
        int contractVersion,
        UUID analysisId,
        UUID batchId,
        UUID targetGroupId,
        UUID hypothesisId,
        String relationFamily,
        UUID candidateId,
        long candidateLifecycleVersion,
        String evaluationFingerprint,
        UUID runId,
        long targetGeneration,
        UUID sourceEventId,
        UUID targetEventId,
        EventSnapshot source,
        EventSnapshot target,
        String analysisVersion,
        String groupInputFingerprint,
        String inputFingerprint,
        String contextFingerprint,
        Temporal temporal,
        String recommendedRelationType,
        String assessmentConclusion,
        List<String> reasonCodes,
        Double confidence,
        List<MechanismStep> mechanismChain,
        List<EvidenceLink> evidenceLinks,
        List<AlternativeCause> alternativeCauses,
        List<String> assumptions,
        List<String> uncertaintyCodes,
        List<String> uncertainties,
        String rationale,
        List<CatalogEvidence> evidenceCatalog,
        String qualityStatus,
        Analyzer analyzer,
        UUID reusedFromAnalysisId,
        Instant completedAt,
        UUID correlationId,
        UUID causationId,
        List<RetrievedMechanism> retrievedMechanisms) {
    public static final int CONTRACT_VERSION = 2;
    public static final String COMPLETED_TOPIC = "causal-assessment.completed.v2";

    public CausalAnalysisDetail {
        reasonCodes = copy(reasonCodes);
        mechanismChain = copy(mechanismChain);
        evidenceLinks = copy(evidenceLinks);
        alternativeCauses = copy(alternativeCauses);
        assumptions = copy(assumptions);
        uncertaintyCodes = copy(uncertaintyCodes);
        uncertainties = copy(uncertainties);
        evidenceCatalog = copy(evidenceCatalog);
        retrievedMechanisms = copy(retrievedMechanisms);
    }

    private static <T> List<T> copy(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    /** Exact Event facts and evidence versions used by the result; time is the temporal operand. */
    public record EventSnapshot(
            UUID eventId,
            long factsVersion,
            String factsFingerprint,
            String eventType,
            Instant start,
            Instant endExclusive,
            String granularity,
            String lifecycle,
            long requestedMembershipVersion,
            long membershipVersion,
            String evidenceSetFingerprint,
            boolean evidenceBaseline) {}

    /** Stage-2 deterministic temporal result for {@code source -> target}. */
    public record Temporal(
            String relation, String plausibility, Long gapSeconds, List<String> reasonCodes, String policyVersion) {
        public Temporal {
            reasonCodes = copy(reasonCodes);
        }
    }

    public record MechanismStep(
            int sequence,
            String stepRef,
            String causeRef,
            String effectRef,
            String change,
            List<String> evidenceIds,
            String support,
            List<String> uncertainties) {
        public MechanismStep {
            evidenceIds = copy(evidenceIds);
            uncertainties = copy(uncertainties);
        }
    }

    public record EvidenceLink(
            String evidenceId,
            String evidenceRole,
            String position,
            String targetKind,
            String targetRef,
            String assertionMode,
            String strength,
            String rationale) {}

    public record AlternativeCause(String description, List<String> evidenceIds, String relativePlausibility) {
        public AlternativeCause {
            evidenceIds = copy(evidenceIds);
        }
    }

    /** Pair-local path retrieval supplied to analysis and review; it is not itself causal evidence. */
    public record RetrievedMechanism(List<UUID> intermediateEventIds, List<String> evidenceIds, int retrievalRank) {
        public RetrievedMechanism {
            intermediateEventIds = copy(intermediateEventIds);
            evidenceIds = copy(evidenceIds);
        }
    }

    /**
     * One item of the exact historical evidence catalog; {@code statement} is bounded normalized text.
     * {@code kind} is MENTION or RELATION_CLAIM; a claim item names the claim, the Events it claims as
     * cause and effect, its claim kind (EXPLICIT/IMPLIED) and hedging, and its statement is the quote.
     */
    public record CatalogEvidence(
            UUID eventId,
            String evidenceId,
            UUID mentionId,
            UUID articleId,
            String publisherKey,
            String provenanceFingerprint,
            long membershipVersion,
            boolean baseline,
            Instant publishedAt,
            String statement,
            String kind,
            UUID claimId,
            UUID causeEventId,
            UUID effectEventId,
            String claimKind,
            Boolean hedged,
            String claimBindingState,
            Boolean canonicalClaimEvidence,
            Boolean authorPresentsAsExplanation,
            String polarity) {
        public CatalogEvidence {
            kind = kind == null ? "MENTION" : kind;
        }

        public CatalogEvidence(
                UUID eventId,
                String evidenceId,
                UUID mentionId,
                UUID articleId,
                String publisherKey,
                String provenanceFingerprint,
                long membershipVersion,
                boolean baseline,
                Instant publishedAt,
                String statement,
                String kind,
                UUID claimId,
                UUID causeEventId,
                UUID effectEventId,
                String claimKind,
                Boolean hedged) {
            this(
                    eventId,
                    evidenceId,
                    mentionId,
                    articleId,
                    publisherKey,
                    provenanceFingerprint,
                    membershipVersion,
                    baseline,
                    publishedAt,
                    statement,
                    kind,
                    claimId,
                    causeEventId,
                    effectEventId,
                    claimKind,
                    hedged,
                    null,
                    null,
                    null,
                    null);
        }

        public CatalogEvidence(
                UUID eventId,
                String evidenceId,
                UUID mentionId,
                UUID articleId,
                String publisherKey,
                String provenanceFingerprint,
                long membershipVersion,
                boolean baseline,
                Instant publishedAt,
                String statement) {
            this(
                    eventId,
                    evidenceId,
                    mentionId,
                    articleId,
                    publisherKey,
                    provenanceFingerprint,
                    membershipVersion,
                    baseline,
                    publishedAt,
                    statement,
                    "MENTION",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
    }

    public record Analyzer(
            String analyzerVersion,
            String promptVersion,
            String schemaVersion,
            String route,
            String provider,
            String model) {}
}
