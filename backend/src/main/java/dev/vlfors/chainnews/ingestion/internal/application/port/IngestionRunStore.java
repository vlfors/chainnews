package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.application.IngestionAlreadyRunningException;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;

import java.util.UUID;

public interface IngestionRunStore {

    /**
     * Starts a RUNNING run. At most one run per source may be RUNNING across all instances; a run left RUNNING
     * longer than the stale timeout is closed first.
     *
     * @throws IngestionAlreadyRunningException if another non-stale run of the source is RUNNING
     */
    UUID start(UUID sourceId, NewsQuery query, UUID correlationId);

    void recordFailure(UUID runId, NewsFetchFailure failure);

    void complete(UUID runId, int discovered, int stored, int duplicates, int failed);

    void fail(UUID runId, Throwable failure);
}
