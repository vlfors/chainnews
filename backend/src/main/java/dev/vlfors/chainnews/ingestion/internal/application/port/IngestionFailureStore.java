package dev.vlfors.chainnews.ingestion.internal.application.port;

import java.util.UUID;

public interface IngestionFailureStore {

    IngestionFailureDecision record(UUID ingestionRunId, UUID sourceId, NewsFetchFailure failure);

    void resolve(UUID sourceId, String location);
}
