package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;
import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs a queued re-extraction once per request event. A redelivered message
 * is skipped by the consumer inbox before any provider call.
 */
final class ArticleReextractionKafkaConsumer {

    private final ObjectMapper objectMapper;
    private final IdempotentEventProcessor eventProcessor;
    private final ExtractPersistedArticleEvents extraction;
    private final EventExtractionReprocessingProperties properties;

    ArticleReextractionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ExtractPersistedArticleEvents extraction,
            EventExtractionReprocessingProperties properties) {
        this.objectMapper = objectMapper;
        this.eventProcessor = eventProcessor;
        this.extraction = extraction;
        this.properties = properties;
    }

    @KafkaListener(
            topics = "${chainnews.events.extraction.reprocessing.topic:article.reextraction-requested.v1}",
            groupId = "${chainnews.events.extraction.reprocessing.consumer-name:article-event-reextraction-v1}",
            containerFactory = "articleReextractionKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, ArticleReextractionRequestedMessage.class);
        if (message.schemaVersion() != ArticleReextractionRequestedMessage.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported article re-extraction schema: " + message.schemaVersion());
        }
        try (var ignoredCorrelation =
                MDC.putCloseable("correlationId", message.correlationId().toString())) {
            eventProcessor.process(
                    new ConsumedEvent(
                            properties.consumerName(),
                            message.eventId(),
                            ArticleReextractionRequestedMessage.EVENT_TYPE_PREFIX + message.extractionFingerprintId()),
                    () -> extraction.reextract(message.articleId(), message.eventId(), message.supersededRunId()));
        }
    }
}
