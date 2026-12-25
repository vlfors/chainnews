package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.extraction.ArticleSegmenter;
import dev.vlfors.chainnews.events.internal.application.classification.ClassifyEventMention;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraftConverter;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionValidator;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractArticleEvents;
import dev.vlfors.chainnews.events.internal.application.extraction.ExtractPersistedArticleEvents;
import dev.vlfors.chainnews.events.internal.application.port.ArticleForExtractionReader;
import dev.vlfors.chainnews.events.internal.application.port.ArticleProcessingStateStore;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.ExtractionResultStore;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionClassificationStore;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallOutcomeUnknownException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
    EventExtractionMessagingProperties.class,
    EventExtractionDeadLetterProperties.class,
    EventExtractionReprocessingProperties.class,
    ArticleReextractionAdminProperties.class
})
@ConditionalOnProperty(prefix = "chainnews.events.extraction", name = "enabled", havingValue = "true")
class EventExtractionFlowConfiguration {

    /** DLT header naming the pipeline stage that exhausted its retries. */
    static final String FAILURE_STAGE_HEADER = "chainnews-failure-stage";

    static final String EXTRACTION_REPROCESSING_STAGE = "EXTRACTION_REPROCESSING";

    @Bean
    ClassifyEventMention classifyEventMention(EventMentionClassificationStore store) {
        return new ClassifyEventMention(store);
    }

    @Bean
    ExtractArticleEvents extractArticleEvents(
            EventExtractor extractor,
            @Value("${chainnews.events.extraction.propositions-v2-enabled:false}") boolean propositionsV2) {
        return new ExtractArticleEvents(
                new ArticleSegmenter(),
                extractor,
                new EventMentionDraftConverter(new EventMentionValidator()),
                propositionsV2);
    }

    @Bean
    ExtractPersistedArticleEvents extractPersistedArticleEvents(
            ArticleForExtractionReader articleReader,
            ArticleProcessingStateStore articleStates,
            ExtractArticleEvents extraction,
            ExtractionResultStore results) {
        return new ExtractPersistedArticleEvents(articleReader, articleStates, extraction, results);
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, String> eventExtractionKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            EventExtractionMessagingProperties properties,
            EventExtractionDeadLetterProperties deadLetter,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            ExtractPersistedArticleEvents extraction) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        factory.getContainerProperties().setDeliveryAttemptHeader(true);
        var recoverer = new NewsReceivedDeadLetterRecoverer(
                new DeadLetterPublishingRecoverer(
                        kafkaTemplate,
                        (record, exception) ->
                                new TopicPartition(deadLetter.resolvedTopic(record.topic()), record.partition())),
                objectMapper,
                extraction);
        var boundedRetries = deadLetter.maxAttempts() - 1L;
        var errorHandler = new DefaultErrorHandler(
                recoverer, PaidBudgetKafkaBackOff.trackingBackOff(properties.retryDelay(), boundedRetries));
        errorHandler.addNotRetryableExceptions(IllegalArgumentException.class);
        errorHandler.setBackOffFunction((record, exception) ->
                PaidBudgetKafkaBackOff.forFailure(exception, properties.retryDelay(), boundedRetries));
        factory.setCommonErrorHandler(errorHandler);
        return factory;
    }

    @Bean
    NewsReceivedExtractionKafkaConsumer newsReceivedExtractionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ExtractPersistedArticleEvents extraction,
            EventExtractionMessagingProperties properties) {
        return new NewsReceivedExtractionKafkaConsumer(objectMapper, eventProcessor, extraction, properties);
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, String> articleReextractionKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            EventExtractionMessagingProperties properties,
            EventExtractionDeadLetterProperties deadLetter,
            KafkaTemplate<String, String> kafkaTemplate) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        var recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate, (record, exception) -> new TopicPartition(record.topic() + ".DLT", record.partition()));
        recoverer.setHeadersFunction((record, exception) -> {
            var headers = new RecordHeaders();
            headers.add(FAILURE_STAGE_HEADER, EXTRACTION_REPROCESSING_STAGE.getBytes(StandardCharsets.UTF_8));
            return headers;
        });
        var boundedRetries = deadLetter.maxAttempts() - 1L;
        var errorHandler = new DefaultErrorHandler(
                recoverer, PaidBudgetKafkaBackOff.trackingBackOff(properties.retryDelay(), boundedRetries));
        errorHandler.addNotRetryableExceptions(IllegalArgumentException.class, PaidCallOutcomeUnknownException.class);
        errorHandler.setBackOffFunction((record, exception) ->
                PaidBudgetKafkaBackOff.forFailure(exception, properties.retryDelay(), boundedRetries));
        factory.setCommonErrorHandler(errorHandler);
        return factory;
    }

    @Bean
    ArticleReextractionKafkaConsumer articleReextractionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ExtractPersistedArticleEvents extraction,
            EventExtractionReprocessingProperties properties) {
        return new ArticleReextractionKafkaConsumer(objectMapper, eventProcessor, extraction, properties);
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.events.extraction.reextraction-admin",
            name = "enabled",
            havingValue = "true")
    ArticleReextractionRequests articleReextractionRequests(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventExtractionReprocessingProperties reprocessing,
            ArticleReextractionAdminProperties admin,
            EventExtractor extractor,
            Clock clock) {
        return new ArticleReextractionRequests(jdbcClient, objectMapper, reprocessing, admin, extractor, clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.events.extraction.reprocessing", name = "enabled", havingValue = "true")
    JdbcArticleReextractionScanner articleReextractionScanner(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventExtractionReprocessingProperties properties,
            EventExtractor extractor,
            Clock clock) {
        return new JdbcArticleReextractionScanner(jdbcClient, objectMapper, properties, extractor, clock);
    }
}
