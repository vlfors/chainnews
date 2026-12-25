package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record NewsFetchBatch(List<FetchedArticle> articles, List<NewsFetchFailure> failures, Instant completedThrough) {

    public NewsFetchBatch {
        articles = List.copyOf(articles);
        failures = List.copyOf(failures);
        completedThrough = Objects.requireNonNull(completedThrough, "completedThrough must not be null");
    }

    public int discovered() {
        return articles.size() + failures.size();
    }
}
