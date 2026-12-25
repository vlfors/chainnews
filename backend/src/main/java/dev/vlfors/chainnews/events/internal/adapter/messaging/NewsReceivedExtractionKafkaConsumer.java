package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;
import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.ObjectMapper;

/** Starts extraction after a committed article is delivered through Kafka. */
final class NewsReceivedExtractionKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(NewsReceivedExtractionKafkaConsumer.class);

    private final ObjectMapper objectMapper;
    private final IdempotentEventProcessor eventProcessor;
    private final ExtractPersistedArticleEvents extraction;
    private final EventExtractionMessagingProperties properties;

    NewsReceivedExtractionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ExtractPersistedArticleEvents extraction,
            EventExtractionMessagingProperties properties) {
        this.objectMapper = objectMapper;
        this.eventProcessor = eventProcessor;
        this.extraction = extraction;
        this.properties = properties;
    }

    @KafkaListener(
            topics = "${chainnews.events.extraction.messaging.topic:news.received}",
            groupId = "${chainnews.events.extraction.messaging.consumer-name:article-event-extraction-v1}",
            containerFactory = "eventExtractionKafkaListenerContainerFactory")
    void consume(String payload) {
        var message = objectMapper.readValue(payload, NewsReceivedMessage.class);
        if (message.schemaVersion() != NewsReceivedMessage.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported news.received schema: " + message.schemaVersion());
        }
        try (var ignoredCorrelation =
                MDC.putCloseable("correlationId", message.correlationId().toString())) {
            try {
                eventProcessor.process(
                        new ConsumedEvent(properties.consumerName(), message.eventId(), NewsReceivedMessage.EVENT_TYPE),
                        () -> extractOrDefer(message));
            } catch (RuntimeException failure) {
                if (!causedByBudgetBlock(failure)) {
                    log.warn(
                            "Event extraction delivery failed articleId={} eventId={} failureType={} rootCauseType={}",
                            message.articleId(),
                            message.eventId(),
                            failure.getClass().getSimpleName(),
                            rootCause(failure).getClass().getSimpleName(),
                            failure);
                }
                throw failure;
            }
        }
    }

    private void extractOrDefer(NewsReceivedMessage message) {
        try {
            extraction.execute(message.articleId(), message.eventId());
        } catch (PaidCallOutcomeUnknownException unknown) {
            extraction.markPaidOutcomeUnknown(message.articleId());
            log.warn(
                    "Article extraction awaiting paid call reconciliation articleId={} eventId={} code={}",
                    message.articleId(),
                    message.eventId(),
                    unknown.failureCode());
        }
    }

    private static boolean causedByBudgetBlock(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PaidBudgetBlockedException) return true;
        }
        return false;
    }

    private static Throwable rootCause(Throwable failure) {
        var root = failure;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root;
    }
}
