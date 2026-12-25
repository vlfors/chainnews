package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.adapter.embedding.EventEmbeddingProperties;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionProgressionPolicy;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregator;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalPolicy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EventResolutionProcessingVersionTest {

    private static final EventMentionNormalizationDescriptor NORMALIZATION =
            new EventMentionNormalizationDescriptor("normalization-v1", "entity-resolution-v1");
    private static final EventEmbeddingProperties EMBEDDING =
            new EventEmbeddingProperties(false, "ollama", "test-model", "test-model-v1", 2, null);

    @Test
    void fingerprintCoversProgressionRolePolicyAndConstraintVersions() {
        var components = EventResolutionProcessingVersion.versionComponents(NORMALIZATION, EMBEDDING);

        assertThat(components)
                .contains(
                        EventMentionProgressionPolicy.VERSION,
                        EventTypeResolutionPolicy.VERSION,
                        CandidateRetrievalPolicy.VERSION,
                        CanonicalConstraintAggregator.VERSION,
                        CanonicalConstraintAggregator.CONSTRAINTS_SCHEMA_VERSION);
    }

    @Test
    void fingerprintChangesWhenAnyComponentChanges() {
        var messaging =
                new EventResolutionMessagingProperties(true, "topic", "consumer", "resolution-processing", null);
        var current = new EventResolutionProcessingVersion(messaging, NORMALIZATION, EMBEDDING);
        var changedNormalization = new EventResolutionProcessingVersion(
                messaging,
                new EventMentionNormalizationDescriptor("normalization-v2", "entity-resolution-v1"),
                EMBEDDING);

        assertThat(current.value()).startsWith("resolution-processing-");
        assertThat(changedNormalization.value()).isNotEqualTo(current.value());
    }

    @Test
    void longConfiguredPrefixPreservesTheExistingFingerprintFormatAndLength() {
        var messaging =
                new EventResolutionMessagingProperties(true, "topic", "consumer", "v".repeat(133) + "-truncated", null);

        var version = new EventResolutionProcessingVersion(messaging, NORMALIZATION, EMBEDDING);

        assertThat(version.value()).hasSize(150).matches("v{133}-[0-9a-f]{16}");
    }
}
