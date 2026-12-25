package dev.vlfors.chainnews.ingestion.internal.domain;

import java.time.Instant;
import java.util.Objects;

public record NewsFetchRequest(NewsQuery query, Instant fromInclusive, Instant toInclusive) {

    public NewsFetchRequest {
        query = Objects.requireNonNull(query, "query must not be null");
        fromInclusive = Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        toInclusive = Objects.requireNonNull(toInclusive, "toInclusive must not be null");
        if (!fromInclusive.isBefore(toInclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toInclusive");
        }
    }
}
