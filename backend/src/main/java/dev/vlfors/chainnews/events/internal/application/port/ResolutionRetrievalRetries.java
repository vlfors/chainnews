package dev.vlfors.chainnews.events.internal.application.port;

import java.util.UUID;

/**
 * Bounded retry state for a mention whose candidate snapshot could not be read.
 * A later attempt may replace that state. An exhausted attempt stays unresolved.
 */
public interface ResolutionRetrievalRetries {

    int DEFAULT_MAX_ATTEMPTS = 3;

    ResolutionRetrievalRetries NONE = new ResolutionRetrievalRetries() {
        @Override
        public Schedule failed(UUID mentionId, String processingVersion, String reason) {
            return new Schedule(1, DEFAULT_MAX_ATTEMPTS, false);
        }

        @Override
        public void resolved(UUID mentionId) {}
    };

    Schedule failed(UUID mentionId, String processingVersion, String reason);

    void resolved(UUID mentionId);

    record Schedule(int attempt, int maxAttempts, boolean exhausted) {}
}
