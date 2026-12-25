package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.time.Instant;

public record NewsFetchFailure(String location, NewsFetchFailureType type, String reason, Instant publishedAt) {

    public NewsFetchFailure(String location, String reason) {
        this(location, NewsFetchFailureType.MAPPING_FAILED, reason, null);
    }

    public NewsFetchFailure {
        location = requireText(location, "location");
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        reason = requireText(reason, "reason");
    }

    public static NewsFetchFailure permanent(
            String location, NewsFetchFailureType type, String reason, Instant publishedAt) {
        if (type.isRetryable()) {
            throw new IllegalArgumentException("Permanent failure type must not be retryable");
        }
        return new NewsFetchFailure(location, type, reason, publishedAt);
    }

    public static NewsFetchFailure retryable(
            String location, NewsFetchFailureType type, String reason, Instant publishedAt) {
        if (!type.isRetryable()) {
            throw new IllegalArgumentException("Retryable failure type must be retryable");
        }
        if (publishedAt == null) {
            throw new IllegalArgumentException("Retryable failure requires publishedAt");
        }
        return new NewsFetchFailure(location, type, reason, publishedAt);
    }

    public boolean isRetryable() {
        return type.isRetryable();
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }
}
