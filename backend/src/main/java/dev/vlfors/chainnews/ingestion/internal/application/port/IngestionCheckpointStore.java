package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IngestionCheckpointStore {

    Optional<Instant> find(UUID sourceId, NewsQuery query);

    void save(UUID sourceId, NewsQuery query, Instant checkpoint);
}
