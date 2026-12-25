package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.adapter.embedding.EventEmbeddingProperties;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionRepresentationBuilder;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregator;
import dev.vlfors.chainnews.events.internal.application.resolution.decision.ResolutionDecisionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.CandidateEventVerifier;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalPolicy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested.MAX_PROCESSING_VERSION_LENGTH;

/** Stable fingerprint of every version that can change resolution output. */
record EventResolutionProcessingVersion(String value) {
    private static final int FINGERPRINT_BYTES = 8;

    EventResolutionProcessingVersion(
            EventResolutionMessagingProperties messaging,
            EventMentionNormalizationDescriptor normalization,
            EventEmbeddingProperties embedding) {
        this(appendFingerprint(
                messaging.processingVersion(),
                fingerprint(String.join("\n", versionComponents(normalization, embedding)))));
    }

    static List<String> versionComponents(
            EventMentionNormalizationDescriptor normalization, EventEmbeddingProperties embedding) {
        return List.of(
                normalization.normalizationVersion(),
                normalization.entityResolutionVersion(),
                embedding.provider(),
                embedding.model(),
                embedding.modelVersion(),
                EventMentionRepresentationBuilder.VERSION,
                CandidateRetrievalPolicy.VERSION,
                EventTimeNormalizer.VERSION,
                ResolutionDecisionPolicy.VERSION,
                EventMentionProgressionPolicy.VERSION,
                EventTypeResolutionPolicy.VERSION,
                CanonicalConstraintAggregator.VERSION,
                CanonicalConstraintAggregator.CONSTRAINTS_SCHEMA_VERSION,
                CandidateEventVerifier.VERSION);
    }

    private static String appendFingerprint(String prefix, String fingerprint) {
        var suffix = "-" + fingerprint;
        var maxPrefixLength = MAX_PROCESSING_VERSION_LENGTH - suffix.length();
        return prefix.substring(0, Math.min(prefix.length(), maxPrefixLength)) + suffix;
    }

    EventResolutionProcessingVersion {
        if (value == null || value.isBlank() || value.length() > MAX_PROCESSING_VERSION_LENGTH) {
            throw new IllegalArgumentException(
                    "Resolution processing version must contain 1.." + MAX_PROCESSING_VERSION_LENGTH + " characters");
        }
    }

    private static String fingerprint(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, FINGERPRINT_BYTES);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
