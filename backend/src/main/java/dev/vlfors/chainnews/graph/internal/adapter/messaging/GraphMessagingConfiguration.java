package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionContractException;
import dev.vlfors.chainnews.graph.internal.application.projection.GraphProjectionNotReadyException;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionInboxStore;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GraphMessagingProperties.class)
class GraphMessagingConfiguration {
    @Bean
    @ConditionalOnProperty(prefix = "chainnews.graph", name = "enabled", havingValue = "true", matchIfMissing = true)
    ConcurrentKafkaListenerContainerFactory<String, String> graphKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory,
            KafkaTemplate<String, String> template,
            GraphMessagingProperties properties,
            ProjectionInboxStore inbox,
            ObjectMapper mapper) {
        var deadLetters = new DeadLetterPublishingRecoverer(
                template,
                (record, exception) ->
                        new TopicPartition(record.topic() + properties.deadLetterSuffix(), record.partition()));
        ConsumerRecordRecoverer recoverer = (record, exception) -> {
            deadLetters.accept(record, exception);
            messageId(record.value(), mapper).ifPresent(inbox::deadLettered);
        };
        var handler = new DefaultErrorHandler(
                recoverer, new FixedBackOff(properties.retryDelay().toMillis(), properties.maxAttempts() - 1L));
        handler.addNotRetryableExceptions(
                GraphProjectionContractException.class, IllegalArgumentException.class, JacksonException.class);
        handler.setBackOffFunction((record, exception) -> pausedBackOff(exception, properties));
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(handler);
        return factory;
    }

    @Bean
    @ConditionalOnProperty(prefix = "chainnews.graph", name = "enabled", havingValue = "true", matchIfMissing = true)
    KafkaReplayProgress graphReplayProgress(
            KafkaAdmin kafkaAdmin, GraphProjectionTopics topics, @Value(GraphProjectionConsumer.GROUP) String groupId) {
        return new KafkaReplayProgress(
                () -> Admin.create(kafkaAdmin.getConfigurationProperties()),
                groupId,
                topics.all(),
                Duration.ofSeconds(10));
    }

    /** Without online consumers there is nothing queued to replay. */
    @Bean
    @ConditionalOnProperty(prefix = "chainnews.graph", name = "enabled", havingValue = "false")
    ReplayProgress noReplayProgress() {
        return new ReplayProgress() {
            @Override
            public ReplayTarget capture() {
                return new ReplayTarget(Map.of());
            }

            @Override
            public long remaining(ReplayTarget target) {
                return 0;
            }
        };
    }

    /** Best effort: an unparseable payload never reached the inbox, so there is nothing to mark. */
    static Optional<UUID> messageId(Object value, ObjectMapper mapper) {
        try {
            var id = mapper.readTree(String.valueOf(value)).get("messageId");
            return id == null || id.isNull() ? Optional.empty() : Optional.of(UUID.fromString(id.asString()));
        } catch (RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    /**
     * While a rebuild runs (or failed) the record keeps its offset and is retried without an attempt
     * limit, so online changes queue in Kafka and replay once readiness is REPLAYING or READY.
     * {@code null} keeps the bounded default back-off.
     */
    static BackOff pausedBackOff(Throwable exception, GraphMessagingProperties properties) {
        for (var cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof GraphProjectionNotReadyException) {
                return new FixedBackOff(properties.retryDelay().toMillis(), FixedBackOff.UNLIMITED_ATTEMPTS);
            }
        }
        return null;
    }
}
