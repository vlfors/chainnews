package dev.vlfors.chainnews.events.internal.application.port;

import java.util.UUID;

/** Updates the ingestion-owned processing projection without exposing JDBC. */
public interface ArticleProcessingStateStore {

    void markProcessing(UUID articleId);

    void markCompleted(UUID articleId);

    /**
     * Records a dead-lettered extraction. {@code failureCode} is a bounded
     * {@code ExtractionFailureCode}, and {@code attempts} is the delivery count.
     * A completed article is never moved back; an unknown article is ignored.
     */
    void markFailed(UUID articleId, String failureCode, int attempts);

    /** Records an extraction awaiting reconciliation of a dispatched paid call. */
    void markPaidOutcomeUnknown(UUID articleId);
}
