package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;

/**
 * Provides source instances configured for this deployment.
 */
public interface NewsSourceCatalog {

    NewsSourceDefinition requireAvailable(String sourceCode);
}
