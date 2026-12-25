package dev.vlfors.chainnews.events.internal.application.embedding;

import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingGenerator;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingStore;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMentionNotFoundException;

import java.util.Objects;
import java.util.UUID;

/**
 * Idempotently calculates and stores the vector of one persisted mention.
 */
public final class EmbedEventMention {

    private final EventMentionNormalizationStore normalizationStore;
    private final EventMentionNormalizationDescriptor normalizationDescriptor;
    private final EventMentionRepresentationBuilder representationBuilder;
    private final EventMentionEmbeddingGenerator generator;
    private final EventMentionEmbeddingStore store;

    public EmbedEventMention(
            EventMentionNormalizationStore normalizationStore,
            EventMentionNormalizationDescriptor normalizationDescriptor,
            EventMentionRepresentationBuilder representationBuilder,
            EventMentionEmbeddingGenerator generator,
            EventMentionEmbeddingStore store) {
        this.normalizationStore = Objects.requireNonNull(normalizationStore, "normalizationStore must not be null");
        this.normalizationDescriptor =
                Objects.requireNonNull(normalizationDescriptor, "normalizationDescriptor must not be null");
        this.representationBuilder =
                Objects.requireNonNull(representationBuilder, "representationBuilder must not be null");
        this.generator = Objects.requireNonNull(generator, "generator must not be null");
        this.store = Objects.requireNonNull(store, "store must not be null");
    }

    public EventMentionEmbedding execute(UUID mentionId) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        var normalized = normalizationStore
                .find(mentionId, normalizationDescriptor)
                .orElseThrow(() -> new NormalizedEventMentionNotFoundException(mentionId, normalizationDescriptor));
        var representation = representationBuilder.build(normalized);
        var descriptor = Objects.requireNonNull(generator.descriptor(), "generator descriptor must not be null");
        var identity = new EventMentionEmbeddingIdentity(
                mentionId,
                normalized.classificationVersion(),
                representation.version(),
                representation.hash(),
                descriptor.provider(),
                descriptor.model(),
                descriptor.modelVersion());
        var expectedDimensions = descriptor.expectedDimensions();

        var existing = store.find(identity);
        if (existing.isPresent()) {
            var embedding = existing.orElseThrow();
            requireDimensions(expectedDimensions, embedding.dimensions());
            return embedding;
        }

        var generated = Objects.requireNonNull(
                generator.generateWithUsage(representation.content()), "generator vector must not be null");
        var vector = generated.vector();
        requireDimensions(expectedDimensions, vector.size());

        return store.saveIfAbsent(new EventMentionEmbedding(
                UUID.randomUUID(), identity, representation.content(), vector, generated.inputTokens()));
    }

    private static void requireDimensions(Integer expectedDimensions, int actualDimensions) {
        if (expectedDimensions != null && actualDimensions != expectedDimensions) {
            throw new EmbeddingDimensionMismatchException(expectedDimensions, actualDimensions);
        }
    }
}
