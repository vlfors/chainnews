package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

/**
 * Retryable technical failure of candidate retrieval.
 */
public final class CandidateRetrievalException extends RuntimeException {

    public CandidateRetrievalException(String message, Throwable cause) {
        super(message, cause);
    }
}
