package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import dev.vlfors.chainnews.validation.internal.application.ValidationContractException;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

/**
 * Retryable: database unavailability, serialization failures, a detail not yet visible. Permanent
 * (dead letter): invalid envelopes, header/detail conflicts, unknown identity, corrupted context.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ValidationMessagingProperties.class)
class ValidationMessagingConfiguration {
    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.validation",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    ConcurrentKafkaListenerContainerFactory<String, String> validationKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            KafkaTemplate<String, String> kafkaTemplate,
            ValidationMessagingProperties properties) {
        var recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) ->
                        new TopicPartition(record.topic() + properties.deadLetterSuffix(), record.partition()));
        var handler = new DefaultErrorHandler(
                recoverer, new FixedBackOff(properties.retryDelay().toMillis(), properties.maxAttempts() - 1L));
        handler.addNotRetryableExceptions(
                IllegalArgumentException.class, ValidationContractException.class, JacksonException.class);
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(handler);
        return factory;
    }
}
