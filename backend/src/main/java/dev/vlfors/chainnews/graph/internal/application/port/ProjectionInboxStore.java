package dev.vlfors.chainnews.graph.internal.application.port;

import java.time.Instant;
import java.util.UUID;

public interface ProjectionInboxStore {
    Receipt receive(
            UUID messageId,
            String aggregateType,
            UUID aggregateId,
            long version,
            String fingerprint,
            Instant receivedAt);

    void complete(UUID messageId, String outcome, Instant completedAt);

    void fail(UUID messageId, String errorCode, boolean retryable, Instant failedAt);
    /** The transport gave up and dead-lettered the delivery; it is no longer pending. */
    void deadLettered(UUID messageId);

    enum Receipt {
        NEW,
        RETRY,
        COMPLETED,
        REJECTED
    }
}
