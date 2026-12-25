package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import dev.vlfors.chainnews.candidates.internal.adapter.persistence.CandidateFactsContractException;
import dev.vlfors.chainnews.candidates.internal.application.port.CandidateSearchTelemetry;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CandidateMessagingProperties.class)
class CandidateMessagingConfiguration {
    @Bean
    @ConditionalOnProperty(
            prefix = "chainnews.candidates",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    ConcurrentKafkaListenerContainerFactory<String, String> candidateKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            KafkaTemplate<String, String> kafkaTemplate,
            CandidateMessagingProperties properties,
            CandidateSearchTelemetry telemetry) {
        var recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) ->
                        new TopicPartition(properties.resolvedDeadLetterTopic(record.topic()), record.partition()));
        var counting = (ConsumerRecordRecoverer) (record, exception) -> {
            telemetry.deadLetter();
            recoverer.accept(record, exception);
        };
        var handler = new DefaultErrorHandler(
                counting, new FixedBackOff(properties.retryDelay().toMillis(), properties.maxAttempts() - 1L));
        // Malformed payloads and values outside the closed catalogs never heal on retry.
        handler.addNotRetryableExceptions(
                IllegalArgumentException.class, CandidateFactsContractException.class, JacksonException.class);
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(handler);
        return factory;
    }
}
