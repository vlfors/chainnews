package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;

import java.util.UUID;

/**
 * Persists the source registry used by ingestion audit records.
 */
public interface NewsSourceRepository {

    /**
     * Idempotently registers or updates an available source and verifies the
     * database runtime switch.
     *
     * @return persistent source identifier
     */
    UUID registerAndRequireEnabled(NewsSourceDefinition source);
}
