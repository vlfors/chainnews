package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.util.UUID;

/**
 * Outbound port for idempotent article persistence and delivery auditing.
 */
public interface ArticleStore {

    /**
     * Stores a canonical article if it is new and always records the delivery in the run.
     *
     * @return the canonical article id and whether it was stored or already present
     */
    ArticleSaveResult save(UUID sourceId, UUID ingestionRunId, FetchedArticle fetchedArticle);
}
