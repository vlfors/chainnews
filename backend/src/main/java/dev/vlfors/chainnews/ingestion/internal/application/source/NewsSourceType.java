package dev.vlfors.chainnews.ingestion.internal.application.source;

/**
 * Selects the outbound news-source port implementation for a configured source.
 * GOOGLE_NEWS_RSS and GNEWS_API are implemented in the current slice.
 */
public enum NewsSourceType {
    GOOGLE_NEWS_RSS,
    GNEWS_API,
    GENERIC_RSS,
    REST_API,
    FILE_IMPORT
}
