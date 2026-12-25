package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;

import java.util.Objects;

public final class ArticleContentEnrichmentException extends RuntimeException {

    private final NewsFetchFailureType failureType;

    public ArticleContentEnrichmentException(NewsFetchFailureType failureType, String message) {
        super(message);
        this.failureType = Objects.requireNonNull(failureType, "failureType must not be null");
    }

    public ArticleContentEnrichmentException(NewsFetchFailureType failureType, String message, Throwable cause) {
        super(message, cause);
        this.failureType = Objects.requireNonNull(failureType, "failureType must not be null");
    }

    public NewsFetchFailureType failureType() {
        return failureType;
    }
}
