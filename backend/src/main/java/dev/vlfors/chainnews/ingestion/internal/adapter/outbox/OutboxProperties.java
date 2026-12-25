package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.ingestion.outbox")
record OutboxProperties(
        Boolean enabled,
        String topic,
        Integer batchSize,
        Duration lockDuration,
        Duration retryDelay,
        Integer maxAttempts,
        Duration sendTimeout,
        Boolean requeueEnabled) {

    private static final String DEFAULT_TOPIC = "news.received";
    private static final int DEFAULT_BATCH_SIZE = 50;
    private static final Duration DEFAULT_LOCK_DURATION = Duration.ofSeconds(30);
    private static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(5);
    private static final int DEFAULT_MAX_ATTEMPTS = 10;
    private static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(10);

    OutboxProperties {
        enabled = enabled == null || enabled;
        topic = topic == null ? DEFAULT_TOPIC : topic.strip();
        batchSize = batchSize == null ? DEFAULT_BATCH_SIZE : batchSize;
        lockDuration = lockDuration == null ? DEFAULT_LOCK_DURATION : lockDuration;
        retryDelay = retryDelay == null ? DEFAULT_RETRY_DELAY : retryDelay;
        maxAttempts = maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
        sendTimeout = sendTimeout == null ? DEFAULT_SEND_TIMEOUT : sendTimeout;
        requeueEnabled = requeueEnabled != null && requeueEnabled;

        if (topic.isBlank()) {
            throw new IllegalArgumentException("Outbox topic must not be blank");
        }
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("Outbox batch-size must be between 1 and 1000");
        }
        requirePositive(lockDuration, "lock-duration");
        requirePositive(retryDelay, "retry-delay");
        requirePositive(sendTimeout, "send-timeout");
        if (lockDuration.compareTo(sendTimeout) <= 0) {
            throw new IllegalArgumentException("Outbox lock-duration must be greater than send-timeout");
        }
        if (maxAttempts < 1 || maxAttempts > 100) {
            throw new IllegalArgumentException("Outbox max-attempts must be between 1 and 100");
        }
    }

    private static void requirePositive(Duration value, String property) {
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException("Outbox " + property + " must be positive");
        }
    }
}
