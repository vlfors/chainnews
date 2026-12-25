package dev.vlfors.chainnews.events.internal.application.embedding;

import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingGenerator;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingStore;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMentionNotFoundException;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingTestFixtures.MENTION_ID;
import static dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingTestFixtures.NORMALIZATION_DESCRIPTOR;
import static dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingTestFixtures.normalizedMention;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class EmbedEventMentionTest {

    @Test
    void computesAndStoresOneVectorPerLogicalVersion() {
        var generator = new StubGenerator(3, List.of(0.1F, 0.2F, 0.3F));
        var store = new InMemoryStore();
        var useCase = useCase(normalizedMention(), generator, store);

        var first = useCase.execute(MENTION_ID);
        var repeated = useCase.execute(MENTION_ID);

        assertThat(first).isSameAs(repeated);
        assertThat(first.vector()).containsExactly(0.1F, 0.2F, 0.3F);
        assertThat(first.identity().representationVersion()).isEqualTo(EventMentionRepresentationBuilder.VERSION);
        assertThat(first.identity().provider()).isEqualTo("test-provider");
        assertThat(generator.calls).hasValue(1);
        assertThat(store.values).hasSize(1);
    }

    @Test
    void rejectsUnexpectedVectorDimensionsBeforePersistence() {
        var generator = new StubGenerator(2, List.of(0.1F, 0.2F, 0.3F));
        var store = new InMemoryStore();
        var useCase = useCase(normalizedMention(), generator, store);

        assertThatExceptionOfType(EmbeddingDimensionMismatchException.class)
                .isThrownBy(() -> useCase.execute(MENTION_ID))
                .withMessage("Embedding dimensions mismatch: expected 2, got 3");
        assertThat(store.values).isEmpty();
    }

    @Test
    void failsClearlyForAnUnknownMention() {
        var useCase = useCase(null, new StubGenerator(1, List.of(0.1F)), new InMemoryStore());

        assertThatExceptionOfType(NormalizedEventMentionNotFoundException.class)
                .isThrownBy(() -> useCase.execute(MENTION_ID))
                .withMessageContaining("Normalized event mention not found: " + MENTION_ID);
    }

    private static EmbedEventMention useCase(
            NormalizedEventMention normalizedMention,
            EventMentionEmbeddingGenerator generator,
            EventMentionEmbeddingStore store) {
        return new EmbedEventMention(
                new InMemoryNormalizationStore(normalizedMention),
                NORMALIZATION_DESCRIPTOR,
                new EventMentionRepresentationBuilder(),
                generator,
                store);
    }

    private static final class InMemoryNormalizationStore implements EventMentionNormalizationStore {

        private final NormalizedEventMention mention;

        private InMemoryNormalizationStore(NormalizedEventMention mention) {
            this.mention = mention;
        }

        @Override
        public Optional<NormalizedEventMention> find(UUID mentionId, EventMentionNormalizationDescriptor descriptor) {
            return Optional.ofNullable(mention);
        }

        @Override
        public NormalizedEventMention saveIfAbsent(NormalizedEventMention normalized) {
            return normalized;
        }
    }

    private static final class StubGenerator implements EventMentionEmbeddingGenerator {

        private final AtomicInteger calls = new AtomicInteger();
        private final EmbeddingGeneratorDescriptor descriptor;
        private final List<Float> vector;

        private StubGenerator(int dimensions, List<Float> vector) {
            this.descriptor =
                    new EmbeddingGeneratorDescriptor("test-provider", "test-model", "test-model-v1", dimensions);
            this.vector = vector;
        }

        @Override
        public EmbeddingGeneratorDescriptor descriptor() {
            return descriptor;
        }

        @Override
        public List<Float> generate(String input) {
            calls.incrementAndGet();
            return vector;
        }
    }

    private static final class InMemoryStore implements EventMentionEmbeddingStore {

        private final Map<EventMentionEmbeddingIdentity, EventMentionEmbedding> values = new HashMap<>();

        @Override
        public Optional<EventMentionEmbedding> find(EventMentionEmbeddingIdentity identity) {
            return Optional.ofNullable(values.get(identity));
        }

        @Override
        public EventMentionEmbedding saveIfAbsent(EventMentionEmbedding embedding) {
            return values.computeIfAbsent(embedding.identity(), ignored -> embedding);
        }
    }
}
