package dev.vlfors.chainnews.events.internal.application.embedding;

/**
 * The embedding provider did not return a vector. The caller may retry.
 * Programming errors are not wrapped in this exception.
 */
public final class EmbeddingUnavailableException extends RuntimeException {

    public EmbeddingUnavailableException(Throwable cause) {
        super("Embedding provider is unavailable", cause);
    }
}
