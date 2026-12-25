package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** HTTP representation for an article obtained outside a source adapter. */
record ManualArticleRequest(
        UUID sourceId,
        UUID ingestionRunId,
        UUID correlationId,
        String providerExternalId,
        URI originalUrl,
        URI canonicalUrl,
        String title,
        String publisher,
        Instant publishedAt,
        String content,
        String language) {

    ManualArticleRequest {
        Objects.requireNonNull(sourceId, "sourceId must not be null");
        Objects.requireNonNull(ingestionRunId, "ingestionRunId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
    }

    FetchedArticle toFetchedArticle() {
        return FetchedArticle.withoutPayload(new NewsArticle(
                providerExternalId, originalUrl, canonicalUrl, title, publisher, publishedAt, content, language));
    }
}
