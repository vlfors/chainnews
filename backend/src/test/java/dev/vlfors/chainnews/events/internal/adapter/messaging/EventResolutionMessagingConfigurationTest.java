package dev.vlfors.chainnews.events.internal.adapter.messaging;

import dev.vlfors.chainnews.llmbudget.admission.PaidBudgetBlockedException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EventResolutionMessagingConfigurationTest {

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void publishesToDeadLetterTopicAfterAttemptsAreExhausted() {
        var kafkaTemplate = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        var broker = new Node(1, "localhost", 9092);
        var handler = (DefaultErrorHandler) new EventResolutionMessagingConfiguration()
                .eventResolutionKafkaErrorHandler(
                        new EventResolutionMessagingProperties(true, "resolution.v1", null, null, Duration.ofMillis(1)),
                        new EventResolutionDeadLetterProperties(null, 2),
                        kafkaTemplate);
        var record = new ConsumerRecord<String, String>("resolution.v1", 2, 7L, "mention", "payload");
        var consumer = (Consumer<?, ?>) mock(Consumer.class);
        when(consumer.partitionsFor(eq("resolution.v1.DLT"), any(Duration.class)))
                .thenReturn(List.of(
                        new PartitionInfo("resolution.v1.DLT", 0, broker, new Node[] {broker}, new Node[] {broker}),
                        new PartitionInfo("resolution.v1.DLT", 1, broker, new Node[] {broker}, new Node[] {broker}),
                        new PartitionInfo("resolution.v1.DLT", 2, broker, new Node[] {broker}, new Node[] {broker})));
        var container = mock(MessageListenerContainer.class);
        var failure = new IllegalStateException("retrieval unavailable");

        assertThat(handler.handleOne(failure, record, consumer, container)).isFalse();
        assertThat(handler.handleOne(failure, record, consumer, container)).isTrue();

        var published = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(published.capture());
        assertThat(published.getValue().topic()).isEqualTo("resolution.v1.DLT");
        assertThat(published.getValue().partition()).isEqualTo(2);
        assertThat(published.getValue().value()).isEqualTo("payload");
    }

    @Test
    @SuppressWarnings("unchecked")
    void budgetPauseDoesNotExhaustTheFiniteRetryOrPublishToDeadLetter() {
        var kafkaTemplate = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var handler = new EventResolutionMessagingConfiguration()
                .eventResolutionKafkaErrorHandler(
                        new EventResolutionMessagingProperties(true, "resolution.v1", null, null, Duration.ofMillis(1)),
                        new EventResolutionDeadLetterProperties(null, 1),
                        kafkaTemplate);
        var record = new ConsumerRecord<String, String>("resolution.v1", 0, 1L, "mention", "payload");
        var consumer = (Consumer<?, ?>) mock(Consumer.class);
        var container = mock(MessageListenerContainer.class);
        var blocked = new PaidBudgetBlockedException("USD_LIMIT");

        assertThat(handler.handleOne(blocked, record, consumer, container)).isFalse();
        assertThat(handler.handleOne(blocked, record, consumer, container)).isFalse();
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void disablesReprocessingByDefault() {
        var properties = new EventReprocessingProperties(null, null, null, null);

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.batchSize()).isEqualTo(50);
        assertThat(properties.pollInterval()).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void configuresKafkaRetryHandlerAndDefaultDelay() {
        var properties = new EventResolutionMessagingProperties(true, null, null, null, null);

        @SuppressWarnings("unchecked")
        var kafkaTemplate = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var handler = new EventResolutionMessagingConfiguration()
                .eventResolutionKafkaErrorHandler(
                        properties, new EventResolutionDeadLetterProperties(null, null), kafkaTemplate);

        assertThat(properties.retryDelay()).isEqualTo(Duration.ofSeconds(5));
        assertThat(handler).isInstanceOf(DefaultErrorHandler.class);
        assertThat(handler.deliveryAttemptHeader()).isTrue();
    }

    @Test
    void configuresBoundedAttemptsAndDefaultDeadLetterTopic() {
        var properties = new EventResolutionDeadLetterProperties(null, null);

        assertThat(properties.maxAttempts()).isEqualTo(10);
        assertThat(properties.resolvedTopic("resolution.v1")).isEqualTo("resolution.v1.DLT");
    }

    @Test
    void rejectsNonPositiveRetryDelay() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventResolutionMessagingProperties(true, null, null, null, Duration.ZERO));
    }

    @Test
    void rejectsNonPositiveDeadLetterAttempts() {
        assertThatIllegalArgumentException().isThrownBy(() -> new EventResolutionDeadLetterProperties(null, 0));
    }
}
