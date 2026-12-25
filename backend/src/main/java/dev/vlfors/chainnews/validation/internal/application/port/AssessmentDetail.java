package dev.vlfors.chainnews.validation.internal.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Validation's own view of the untrusted, immutable causal assessment detail. Classification values
 * stay strings: unsupported values are classified by verification instead of failing the read.
 */
public record AssessmentDetail(
        int contractVersion,
        UUID analysisId,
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
        String inputFingerprint,
        String contextFingerprint,
        Temporal temporal,
        String recommendedRelationType,
        String assessmentConclusion,
        List<String> reasonCodes,
        Double confidence,
        List<Step> mechanismChain,
        List<Link> evidenceLinks,
        List<Alternative> alternativeCauses,
        List<String> uncertaintyCodes,
        List<String> uncertainties,
        List<CatalogEvidence> evidenceCatalog,
        String qualityStatus,
        Instant completedAt) {
    public AssessmentDetail {
        reasonCodes = copy(reasonCodes);
        mechanismChain = copy(mechanismChain);
        evidenceLinks = copy(evidenceLinks);
        alternativeCauses = copy(alternativeCauses);
        uncertaintyCodes = copy(uncertaintyCodes);
        uncertainties = copy(uncertainties);
        evidenceCatalog = copy(evidenceCatalog);
    }

    static <T> List<T> copy(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    public record EventSnapshot(
            UUID eventId,
            long factsVersion,
            String factsFingerprint,
            String eventType,
            Instant start,
            Instant endExclusive,
            String granularity,
            String lifecycle,
            long membershipVersion,
            boolean evidenceBaseline) {}

    public record Temporal(
            String relation, String plausibility, Long gapSeconds, List<String> reasonCodes, String policyVersion) {
        public Temporal {
            reasonCodes = copy(reasonCodes);
        }
    }

    public record Step(
            int sequence,
            String stepRef,
            String causeRef,
            String effectRef,
            String change,
            List<String> evidenceIds,
            String support) {
        public Step {
            evidenceIds = copy(evidenceIds);
        }
    }

    public record Link(
            String evidenceId,
            String evidenceRole,
            String position,
            String targetKind,
            String targetRef,
            String assertionMode,
            String strength) {}

    public record Alternative(String description, List<String> evidenceIds, String relativePlausibility) {
        public Alternative {
            evidenceIds = copy(evidenceIds);
        }
    }

    /**
     * {@code kind}: MENTION or RELATION_CLAIM; claim fields, including the stored claim kind
     * (EXPLICIT/IMPLIED) and hedging, are present only for a claim.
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
        public static final String RELATION_CLAIM = "RELATION_CLAIM";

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
                String statement,
                String kind,
                UUID claimId,
                UUID causeEventId,
                UUID effectEventId) {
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
                    null,
                    null,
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

        /** An explicit, unhedged article claim; negated claims never reach the catalog. */
        public boolean explicitUnhedgedClaim() {
            return relationClaim() && canonicalClaim() && "EXPLICIT".equals(claimKind) && !Boolean.TRUE.equals(hedged);
        }

        public boolean relationClaim() {
            return RELATION_CLAIM.equals(kind);
        }

        public boolean canonicalClaim() {
            if (Boolean.FALSE.equals(canonicalClaimEvidence)) return false;
            if (claimKind != null && claimKind.contains("PENDING")) return false;
            return claimBindingState == null
                    || "BOUND".equals(claimBindingState)
                    || "LEGACY_BOUND".equals(claimBindingState);
        }
    }
}
