package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.classification.EventLabelNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.MentionResolutionFacts;

import java.util.Objects;

/**
 * Reproducible request for compatible mention embeddings.
 */
public record CandidateSearchRequest(
        EventMentionEmbeddingIdentity sourceIdentity,
        EventType sourceEventType,
        int mentionPoolLimit,
        double minimumSimilarity,
        String retrievalPolicyVersion,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {

    /**
     * An open label is not an ontology. Two still-unclassified mentions may therefore use different labels for
     * the same event. Retrieval may expose such a candidate only at this strong semantic floor; the verifier still
     * requires compatible time, lifecycle and a shared identity anchor before an attachment is admissible.
     */
    public static final double UNCLASSIFIED_SEMANTIC_FALLBACK_MINIMUM_SIMILARITY = 0.92;

    public CandidateSearchRequest {
        Objects.requireNonNull(sourceIdentity, "sourceIdentity must not be null");
        rawTypeLabel = rawTypeLabel == null && sourceEventType != null ? sourceEventType.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (rawTypeLabel.isEmpty()
                || classificationState.isEmpty()
                || classificationVersion <= 0
                || (sourceEventType != null) != "MAPPED".equals(classificationState)
                || sourceIdentity.classificationVersion() != classificationVersion) {
            throw new IllegalArgumentException("invalid classification metadata");
        }
        if (mentionPoolLimit <= 0) {
            throw new IllegalArgumentException("mentionPoolLimit must be positive");
        }
        if (!Double.isFinite(minimumSimilarity) || minimumSimilarity < -1.0 || minimumSimilarity > 1.0) {
            throw new IllegalArgumentException("minimumSimilarity must be finite and between -1 and 1");
        }
        Objects.requireNonNull(retrievalPolicyVersion, "retrievalPolicyVersion must not be null");
        retrievalPolicyVersion = retrievalPolicyVersion.strip();
        if (retrievalPolicyVersion.isEmpty()) {
            throw new IllegalArgumentException("retrievalPolicyVersion must not be blank");
        }
    }

    /** Family fallback is available only before a semantic classification decision exists. */
    public String unclassifiedTypeFamily() {
        if (sourceEventType != null || !"UNCLASSIFIED".equals(classificationState)) return null;
        return UnclassifiedEventTypeFamily.fromRawLabel(rawTypeLabel)
                .map(Enum::name)
                .orElse(null);
    }

    public String normalizedRawTypeLabel() {
        return EventLabelNormalizer.normalize(rawTypeLabel);
    }

    public double unclassifiedSemanticFallbackMinimumSimilarity() {
        return Math.max(minimumSimilarity, UNCLASSIFIED_SEMANTIC_FALLBACK_MINIMUM_SIMILARITY);
    }

    public static CandidateSearchRequest from(
            EventMentionEmbeddingIdentity identity, EventType sourceEventType, CandidateRetrievalPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        return new CandidateSearchRequest(
                identity,
                sourceEventType,
                policy.mentionPoolLimit(),
                policy.minimumSimilarity(),
                policy.version(),
                sourceEventType == null ? "UNCLASSIFIED" : sourceEventType.name(),
                sourceEventType == null ? "UNCLASSIFIED" : "MAPPED",
                identity.classificationVersion());
    }

    public static CandidateSearchRequest from(
            EventMentionEmbeddingIdentity identity, MentionResolutionFacts source, CandidateRetrievalPolicy policy) {
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        return new CandidateSearchRequest(
                identity,
                source.eventType(),
                policy.mentionPoolLimit(),
                policy.minimumSimilarity(),
                policy.version(),
                source.rawTypeLabel(),
                source.classificationState(),
                source.classificationVersion());
    }
}
