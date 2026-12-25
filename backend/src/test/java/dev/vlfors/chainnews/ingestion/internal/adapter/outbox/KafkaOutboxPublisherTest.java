package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaOutboxPublisherTest {

    private static final Instant NOW = Instant.parse("2026-10-09T12:00:00Z");

    @Test
    void marksAnEventPublishedOnlyAfterKafkaAcknowledgesIt() throws Exception {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var event = event(1);
        var properties = properties(3);
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(event));
        allowLeaseRenewal(outbox, event);
        when(kafkaTemplate.send(event.topic(), event.partitionKey(), event.payload()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(event, NOW)).thenReturn(true);
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties, metrics(), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(publisher.publishAvailable()).isEqualTo(1);

        verify(outbox).markPublished(event, NOW);
    }

    @Test
    void schedulesARetryWhenKafkaRejectsAnEvent() {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var event = event(1);
        var properties = properties(3);
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(event));
        allowLeaseRenewal(outbox, event);
        when(kafkaTemplate.send(event.topic(), event.partitionKey(), event.payload()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        when(outbox.markFailed(eq(event), eq(NOW.plusSeconds(5)), any(String.class), eq(false)))
                .thenReturn(true);
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties, metrics(), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(publisher.publishAvailable()).isZero();

        verify(outbox).markFailed(eq(event), eq(NOW.plusSeconds(5)), any(String.class), eq(false));
    }

    @Test
    void movesAnEventToDeadAfterTheAttemptLimit() {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var event = event(3);
        var properties = properties(3);
        var registry = new SimpleMeterRegistry();
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(event));
        allowLeaseRenewal(outbox, event);
        when(kafkaTemplate.send(event.topic(), event.partitionKey(), event.payload()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        when(outbox.markFailed(eq(event), eq(NOW.plusSeconds(5)), any(String.class), eq(true)))
                .thenReturn(true);
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties, new OutboxMetrics(registry), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(publisher.publishAvailable()).isZero();

        verify(outbox).markFailed(eq(event), eq(NOW.plusSeconds(5)), any(String.class), eq(true));
        assertThat(registry.counter("outbox.events.failed").count()).isEqualTo(1);
        assertThat(registry.counter("outbox.events.dead").count()).isEqualTo(1);
    }

    @Test
    void redeliversAfterKafkaAckWhenPublishedMarkerWasNotStored() throws Exception {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var firstAttempt = event(1);
        var registry = new SimpleMeterRegistry();
        var secondAttempt = new ClaimedOutboxEvent(
                firstAttempt.eventId(),
                firstAttempt.correlationId(),
                firstAttempt.topic(),
                firstAttempt.partitionKey(),
                firstAttempt.payload(),
                2,
                UUID.fromString("55555555-5555-5555-5555-555555555555"),
                firstAttempt.queuedAt());
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(firstAttempt), List.of(secondAttempt));
        allowLeaseRenewal(outbox, firstAttempt);
        allowLeaseRenewal(outbox, secondAttempt);
        when(kafkaTemplate.send(firstAttempt.topic(), firstAttempt.partitionKey(), firstAttempt.payload()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(firstAttempt, NOW)).thenReturn(false);
        when(outbox.markPublished(secondAttempt, NOW)).thenReturn(true);
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties(3), new OutboxMetrics(registry), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(publisher.publishAvailable()).isZero();
        assertThat(publisher.publishAvailable()).isEqualTo(1);

        verify(kafkaTemplate, times(2)).send(firstAttempt.topic(), firstAttempt.partitionKey(), firstAttempt.payload());
        assertThat(registry.counter("outbox.lease.lost").count()).isEqualTo(1);
        assertThat(registry.counter("outbox.events.failed").count()).isZero();
        assertThat(registry.counter("outbox.events.published").count()).isEqualTo(1);
    }

    @Test
    void leavesEventInProgressWhenPublishedMarkerThrowsAfterKafkaAck() throws Exception {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var event = event(3);
        var registry = new SimpleMeterRegistry();
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(event));
        allowLeaseRenewal(outbox, event);
        when(kafkaTemplate.send(event.topic(), event.partitionKey(), event.payload()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(event, NOW)).thenThrow(new IllegalStateException("database unavailable"));
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties(3), new OutboxMetrics(registry), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(publisher::publishAvailable)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");

        verify(outbox, never()).markFailed(any(), any(), any(), anyBoolean());
        assertThat(registry.counter("outbox.events.failed").count()).isZero();
        assertThat(registry.counter("outbox.events.dead").count()).isZero();
        assertThat(registry.counter("outbox.lease.lost").count()).isZero();
        assertThat(registry.counter("outbox.events.published").count()).isZero();
    }

    @Test
    void exposesPublishedPendingAndLatencyMetrics() {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var event = event(1);
        var registry = new SimpleMeterRegistry();
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(event));
        allowLeaseRenewal(outbox, event);
        when(outbox.countPending()).thenReturn(7L);
        when(kafkaTemplate.send(event.topic(), event.partitionKey(), event.payload()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(outbox.markPublished(event, NOW)).thenReturn(true);
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties(3), new OutboxMetrics(registry), Clock.fixed(NOW, ZoneOffset.UTC));

        publisher.publishAvailable();

        assertThat(registry.counter("outbox.events.published").count()).isEqualTo(1);
        assertThat(registry.timer("outbox.publish.latency").totalTime(TimeUnit.SECONDS))
                .isEqualTo(10);
        assertThat(registry.get("outbox.events.pending").gauge().value()).isEqualTo(7);
    }

    @Test
    void skipsKafkaSendWhenLeaseWasLostBeforePublication() {
        var outbox = mock(JdbcTransactionalOutbox.class);
        var kafkaTemplate = kafkaTemplate();
        var event = event(1);
        var registry = new SimpleMeterRegistry();
        when(outbox.claim(eq(10), eq(NOW), eq(NOW.plusSeconds(30)), any(UUID.class)))
                .thenReturn(List.of(event));
        when(outbox.renewLease(event, NOW.plusSeconds(30))).thenReturn(false);
        var publisher = new KafkaOutboxPublisher(
                outbox, kafkaTemplate, properties(3), new OutboxMetrics(registry), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(publisher.publishAvailable()).isZero();

        verify(kafkaTemplate, never()).send(any(), any(), any());
        verify(outbox, never()).markPublished(any(), any());
        verify(outbox, never()).markFailed(any(), any(), any(), anyBoolean());
        assertThat(registry.counter("outbox.lease.lost").count()).isEqualTo(1);
    }

    @Test
    void rejectsLeaseThatCannotCoverKafkaSendTimeout() {
        assertThatThrownBy(() -> new OutboxProperties(
                        true,
                        "news.received",
                        10,
                        Duration.ofSeconds(10),
                        Duration.ofSeconds(5),
                        3,
                        Duration.ofSeconds(10),
                        false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Outbox lock-duration must be greater than send-timeout");
    }

    @SuppressWarnings("unchecked")
    private KafkaTemplate<String, String> kafkaTemplate() {
        return mock(KafkaTemplate.class);
    }

    private ClaimedOutboxEvent event(int attemptCount) {
        return new ClaimedOutboxEvent(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                "news.received",
                "33333333-3333-3333-3333-333333333333",
                "{\"eventType\":\"news.received\"}",
                attemptCount,
                UUID.fromString("44444444-4444-4444-4444-444444444444"),
                NOW.minusSeconds(10));
    }

    private OutboxMetrics metrics() {
        return new OutboxMetrics(new SimpleMeterRegistry());
    }

    private void allowLeaseRenewal(JdbcTransactionalOutbox outbox, ClaimedOutboxEvent event) {
        when(outbox.renewLease(event, NOW.plusSeconds(30))).thenReturn(true);
    }

    private OutboxProperties properties(int maxAttempts) {
        return new OutboxProperties(
                true,
                "news.received",
                10,
                Duration.ofSeconds(30),
                Duration.ofSeconds(5),
                maxAttempts,
                Duration.ofSeconds(10),
                false);
    }
}
