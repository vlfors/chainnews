package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.embedding.EmbeddingGeneratorDescriptor;

import java.util.List;
import java.util.Objects;

/**
 * Provider-neutral port for calculating one text embedding.
 */
public interface EventMentionEmbeddingGenerator {

    EmbeddingGeneratorDescriptor descriptor();

    List<Float> generate(String input);

    /** One embedding with the provider-reported input tokens (REL-32); null tokens when unknown. */
    record GeneratedEmbedding(List<Float> vector, Integer inputTokens) {
        public GeneratedEmbedding {
            vector = List.copyOf(Objects.requireNonNull(vector, "vector must not be null"));
        }
    }

    /** Same as {@link #generate}, also reporting usage; adapters without usage keep the default. */
    default GeneratedEmbedding generateWithUsage(String input) {
        return new GeneratedEmbedding(generate(input), null);
    }
}
