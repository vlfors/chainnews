package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;

/**
 * Outbound port for obtaining news from one provider technology.
 */
public interface NewsSource {

    NewsSourceType type();

    NewsFetchBatch fetch(NewsFetchRequest request);
}
