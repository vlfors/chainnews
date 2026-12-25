package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbedding;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionEmbeddingIdentity;

import java.util.Optional;

/**
 * Stores one authoritative vector for a logical mention/model version key.
 */
public interface EventMentionEmbeddingStore {

    Optional<EventMentionEmbedding> find(EventMentionEmbeddingIdentity identity);

    EventMentionEmbedding saveIfAbsent(EventMentionEmbedding embedding);
}
