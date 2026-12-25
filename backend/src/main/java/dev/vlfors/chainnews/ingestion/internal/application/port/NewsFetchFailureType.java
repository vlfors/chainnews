package dev.vlfors.chainnews.ingestion.internal.application.port;

public enum NewsFetchFailureType {
    INVALID_FEED_ENTRY(false),
    URL_RESOLUTION_FAILED(true),
    PUBLISHER_RATE_LIMITED(true),
    PUBLISHER_UNAVAILABLE(true),
    PUBLISHER_REQUEST_FAILED(true),
    PUBLISHER_REJECTED(false),
    INVALID_PUBLISHER_CONTENT(false),
    MAPPING_FAILED(false),
    IDENTITY_CONFLICT(false),
    INVALID_ARTICLE_DATA(false),
    PERSISTENCE_UNAVAILABLE(true);

    private final boolean retryable;

    NewsFetchFailureType(boolean retryable) {
        this.retryable = retryable;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
