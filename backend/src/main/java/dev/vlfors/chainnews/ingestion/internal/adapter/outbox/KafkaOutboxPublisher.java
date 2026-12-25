package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Polls committed outbox rows and publishes them to Kafka with leases, bounded
 * retries, and explicit transitions to published or dead states.
 */
@Component
public class KafkaOutboxPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(KafkaOutboxPublisher.class);
    private static final String MDC_CORRELATION_ID = "correlationId";
    private static final String MDC_EVENT_ID = "eventId";

    private final JdbcTransactionalOutbox outbox;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final OutboxProperties properties;
    private final OutboxMetrics metrics;
    private final Clock clock;

    KafkaOutboxPublisher(
            JdbcTransactionalOutbox outbox,
            KafkaTemplate<String, String> kafkaTemplate,
            OutboxProperties properties,
            OutboxMetrics metrics,
            Clock clock) {
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${chainnews.ingestion.outbox.poll-interval:1s}",
            initialDelayString = "${chainnews.ingestion.outbox.initial-delay:5s}")
    void poll() {
        if (!properties.enabled()) {
            return;
        }
        try {
            publishAvailable();
        } catch (RuntimeException exception) {
            LOG.error("Could not poll transactional outbox", exception);
        }
    }

    public int publishAvailable() {
        try {
            var now = clock.instant();
            var lockToken = UUID.randomUUID();
            var events = outbox.claim(properties.batchSize(), now, now.plus(properties.lockDuration()), lockToken);
            int published = 0;
            for (var event : events) {
                if (publish(event)) {
                    published++;
                }
                if (Thread.currentThread().isInterrupted()) {
                    break;
                }
            }
            return published;
        } finally {
            refreshPendingMetric();
        }
    }

    private boolean publish(ClaimedOutboxEvent event) {
        try (var ignoredCorrelation = MDC.putCloseable(
                        MDC_CORRELATION_ID, event.correlationId().toString());
                var ignoredEvent =
                        MDC.putCloseable(MDC_EVENT_ID, event.eventId().toString())) {
            return sendAndRecordPublication(event);
        }
    }

    private boolean sendAndRecordPublication(ClaimedOutboxEvent event) {
        if (!renewLease(event)) {
            return false;
        }

        try {
            kafkaTemplate
                    .send(event.topic(), event.partitionKey(), event.payload())
                    .get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            markFailed(event, exception);
            return false;
        } catch (Exception exception) {
            markFailed(event, exception);
            return false;
        }

        var publishedAt = clock.instant();
        try {
            if (!outbox.markPublished(event, publishedAt)) {
                metrics.leaseLost();
                LOG.warn(
                        "Outbox event was sent but its lease was lost eventId={} attempt={}",
                        event.eventId(),
                        event.attemptCount());
                return false;
            }
        } catch (RuntimeException exception) {
            LOG.error(
                    "Kafka acknowledged outbox event but PUBLISHED could not be recorded; "
                            + "leaving it IN_PROGRESS for lease recovery eventId={} attempt={}",
                    event.eventId(),
                    event.attemptCount(),
                    exception);
            throw exception;
        }

        metrics.published(event.queuedAt(), publishedAt);
        LOG.info(
                "Outbox event published eventId={} topic={} attempt={}",
                event.eventId(),
                event.topic(),
                event.attemptCount());
        return true;
    }

    private boolean renewLease(ClaimedOutboxEvent event) {
        var lockedUntil = clock.instant().plus(properties.lockDuration());
        try {
            if (outbox.renewLease(event, lockedUntil)) {
                return true;
            }
        } catch (RuntimeException exception) {
            LOG.error(
                    "Could not renew outbox lease before Kafka send; aborting batch eventId={} attempt={}",
                    event.eventId(),
                    event.attemptCount(),
                    exception);
            throw exception;
        }

        metrics.leaseLost();
        LOG.warn(
                "Outbox event lease was lost before Kafka send eventId={} attempt={}",
                event.eventId(),
                event.attemptCount());
        return false;
    }

    private void markFailed(ClaimedOutboxEvent event, Exception failure) {
        var dead = event.attemptCount() >= properties.maxAttempts();
        var availableAt = clock.instant().plus(properties.retryDelay());
        var updated = outbox.markFailed(event, availableAt, failureReason(failure), dead);
        metrics.failed(dead && updated);
        if (!updated) {
            LOG.warn(
                    "Could not update failed outbox event because its lease was lost eventId={} attempt={}",
                    event.eventId(),
                    event.attemptCount(),
                    failure);
        } else if (dead) {
            LOG.error(
                    "Outbox event moved to DEAD eventId={} topic={} attempts={}",
                    event.eventId(),
                    event.topic(),
                    event.attemptCount(),
                    failure);
        } else {
            LOG.warn(
                    "Outbox event publication failed; retry scheduled eventId={} topic={} attempt={}",
                    event.eventId(),
                    event.topic(),
                    event.attemptCount(),
                    failure);
        }
    }

    private void refreshPendingMetric() {
        try {
            metrics.pending(outbox.countPending());
        } catch (RuntimeException exception) {
            LOG.warn("Could not refresh pending outbox metric", exception);
        }
    }

    private String failureReason(Exception exception) {
        if (exception.getMessage() == null || exception.getMessage().isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return exception.getClass().getSimpleName() + ": " + exception.getMessage();
    }
}
