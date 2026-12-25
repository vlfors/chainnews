package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.event.NewsReceived;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.DomainEventPublisher;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.IngestionTelemetry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * Defines the transaction boundary that stores one delivery and records a
 * {@link NewsReceived} event only when a new canonical article is created.
 */
@Service
public class IngestArticle {

    private final ArticleStore articleStore;
    private final DomainEventPublisher eventPublisher;
    private final IngestionTelemetry telemetry;
    private final Clock clock;

    public IngestArticle(
            ArticleStore articleStore, DomainEventPublisher eventPublisher, IngestionTelemetry telemetry, Clock clock) {
        this.articleStore = articleStore;
        this.eventPublisher = eventPublisher;
        this.telemetry = telemetry;
        this.clock = clock;
    }

    @Transactional
    public ArticleSaveOutcome execute(
            UUID sourceId, UUID ingestionRunId, UUID correlationId, FetchedArticle fetchedArticle) {
        Objects.requireNonNull(sourceId, "sourceId must not be null");
        Objects.requireNonNull(ingestionRunId, "ingestionRunId must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(fetchedArticle, "fetchedArticle must not be null");

        var result = articleStore.save(sourceId, ingestionRunId, fetchedArticle);
        if (result.outcome() == ArticleSaveOutcome.STORED) {
            eventPublisher.publish(new NewsReceived(
                    UUID.randomUUID(),
                    correlationId,
                    null,
                    clock.instant(),
                    NewsReceived.CURRENT_SCHEMA_VERSION,
                    ingestionRunId,
                    result.articleId()));
            telemetry.articleIngested();
        }
        return result.outcome();
    }
}
