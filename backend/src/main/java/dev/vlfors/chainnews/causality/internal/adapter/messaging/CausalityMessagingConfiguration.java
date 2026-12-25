package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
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

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CausalityMessagingProperties.class)
class CausalityMessagingConfiguration {
    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.causality",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    ConcurrentKafkaListenerContainerFactory<String, String> causalityKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            KafkaTemplate<String, String> kafkaTemplate,
            CausalityMessagingProperties properties) {
        // The DLT record is the original message plus exception headers; no context or prompt is added.
        var recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) ->
                        new TopicPartition(record.topic() + properties.deadLetterSuffix(), record.partition()));
        var handler = new DefaultErrorHandler(
                recoverer, new FixedBackOff(properties.retryDelay().toMillis(), properties.maxAttempts() - 1L));
        // Malformed payloads and contract violations never heal on retry.
        handler.addNotRetryableExceptions(
                IllegalArgumentException.class, CausalityContractException.class, JacksonException.class);
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(handler);
        return factory;
    }
}
