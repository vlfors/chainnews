package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.util.Objects;
import java.util.UUID;

public record ArticleSaveResult(UUID articleId, ArticleSaveOutcome outcome) {

    public ArticleSaveResult {
        Objects.requireNonNull(articleId, "articleId must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
    }
}
