package dev.vlfors.chainnews.ingestion.internal.application.port;

/**
 * Outbound port for enriching a provider article with content and URL evidence.
 */
@FunctionalInterface
public interface ArticleContentEnricher {

    FetchedArticle enrich(String sourceCode, FetchedArticle fetchedArticle);
}
