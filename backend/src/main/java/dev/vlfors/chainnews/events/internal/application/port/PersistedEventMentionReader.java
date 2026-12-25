package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;

import java.util.Optional;
import java.util.UUID;

/**
 * Loads the immutable raw observation together with its durable mention ID.
 */
public interface PersistedEventMentionReader {

    Optional<PersistedEventMention> findById(UUID mentionId);
}
