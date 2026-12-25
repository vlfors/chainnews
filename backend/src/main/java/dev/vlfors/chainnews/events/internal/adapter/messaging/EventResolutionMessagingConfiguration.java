package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.events.internal.application.IdempotentEventProcessor;
import dev.vlfors.chainnews.events.internal.application.port.ConfirmedIdentityFactsProvider;
import dev.vlfors.chainnews.events.internal.application.port.EventRelationClaimLinkRefresher;
import dev.vlfors.chainnews.events.internal.application.port.EventResolutionWriter;
import dev.vlfors.chainnews.events.internal.application.port.ProvisionalEventReader;
import dev.vlfors.chainnews.events.internal.application.resolution.ReconcileProvisionalEvents;
import dev.vlfors.chainnews.events.internal.application.resolution.ResolveEventMention;
import dev.vlfors.chainnews.events.internal.adapter.embedding.EventEmbeddingProperties;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.apache.kafka.common.TopicPartition;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
    EventResolutionMessagingProperties.class,
    EventResolutionDeadLetterProperties.class,
    EventReprocessingProperties.class,
    EventEmbeddingProperties.class
})
class EventResolutionMessagingConfiguration {

    @Bean
    EventResolutionProcessingVersion eventResolutionProcessingVersion(
            EventResolutionMessagingProperties messaging,
            EventMentionNormalizationDescriptor normalization,
            EventEmbeddingProperties embedding) {
        return new EventResolutionProcessingVersion(messaging, normalization, embedding);
    }

    DefaultErrorHandler eventResolutionKafkaErrorHandler(
            EventResolutionMessagingProperties properties,
            EventResolutionDeadLetterProperties deadLetter,
            KafkaTemplate<String, String> kafkaTemplate) {
        var recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) ->
                        new TopicPartition(deadLetter.resolvedTopic(record.topic()), record.partition()));
        var boundedRetries = deadLetter.maxAttempts() - 1L;
        var errorHandler = new DefaultErrorHandler(
                recoverer, PaidBudgetKafkaBackOff.trackingBackOff(properties.retryDelay(), boundedRetries));
        errorHandler.addNotRetryableExceptions(IllegalArgumentException.class);
        errorHandler.setBackOffFunction((record, exception) ->
                PaidBudgetKafkaBackOff.forFailure(exception, properties.retryDelay(), boundedRetries));
        return errorHandler;
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.events.resolution.messaging",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
    ConcurrentKafkaListenerContainerFactory<String, String> eventResolutionKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            EventResolutionMessagingProperties properties,
            EventResolutionDeadLetterProperties deadLetter,
            KafkaTemplate<String, String> kafkaTemplate) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(eventResolutionKafkaErrorHandler(properties, deadLetter, kafkaTemplate));
        return factory;
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.events.resolution.messaging",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
    EventMentionResolutionKafkaConsumer eventMentionResolutionKafkaConsumer(
            ObjectMapper objectMapper,
            IdempotentEventProcessor eventProcessor,
            ResolveEventMention resolver,
            ConfirmedIdentityFactsProvider identityFactsProvider,
            EventResolutionMessagingProperties properties,
            EventResolutionProcessingVersion processingVersion,
            ProvisionalEventReader provisionalEvents,
            EventRelationClaimLinkRefresher relationLinks,
            @Value("${chainnews.events.resolution.reconciliation-enabled:true}") boolean reconciliationEnabled) {
        var consumer = new EventMentionResolutionKafkaConsumer(
                objectMapper, eventProcessor, resolver, identityFactsProvider, properties, processingVersion);
        // REL-66: provisional Events created only because nothing matched yet are re-resolved after each mention.
        return reconciliationEnabled
                ? consumer.withReconciliation(new ReconcileProvisionalEvents(
                        resolver, provisionalEvents, identityFactsProvider, relationLinks))
                : consumer;
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.events.resolution.reprocessing", name = "enabled", havingValue = "true")
    @ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
    JdbcEventMentionReprocessor eventMentionReprocessor(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper,
            EventResolutionMessagingProperties messaging,
            EventReprocessingProperties properties,
            EventResolutionProcessingVersion processingVersion,
            Clock clock,
            EventResolutionWriter resolutionWriter) {
        return new JdbcEventMentionReprocessor(
                jdbcClient, objectMapper, messaging, properties, processingVersion, clock, resolutionWriter);
    }
}
