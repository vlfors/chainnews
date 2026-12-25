package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import java.util.UUID;

/**
 * Signals that retrieval could not find the exact source embedding version.
 */
public final class SourceEmbeddingNotFoundException extends RuntimeException {

    public SourceEmbeddingNotFoundException(UUID mentionId) {
        super("Source embedding not found for mention: " + mentionId);
    }
}
