package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Opt-in re-extraction of previously processed articles. Disabled by default;
 * the worker consumes already queued jobs whenever extraction is enabled.
 */
@ConfigurationProperties("chainnews.events.extraction.reprocessing")
record EventExtractionReprocessingProperties(
        Boolean enabled,
        Integer batchSize,
        Duration pollInterval,
        Duration initialDelay,
        String topic,
        String consumerName) {

    private static final String DEFAULT_TOPIC = "article.reextraction-requested.v1";
    private static final String DEFAULT_CONSUMER = "article-event-reextraction-v1";

    EventExtractionReprocessingProperties {
        enabled = enabled != null && enabled;
        batchSize = batchSize == null ? 25 : batchSize;
        pollInterval = pollInterval == null ? Duration.ofMinutes(1) : pollInterval;
        initialDelay = initialDelay == null ? Duration.ofSeconds(30) : initialDelay;
        topic = normalized(topic, DEFAULT_TOPIC, "topic");
        consumerName = normalized(consumerName, DEFAULT_CONSUMER, "consumer-name");
        if (batchSize < 1 || batchSize > 1_000) {
            throw new IllegalArgumentException("Event extraction reprocessing batch-size must be between 1 and 1000");
        }
        if (pollInterval.isZero() || pollInterval.isNegative()) {
            throw new IllegalArgumentException("Event extraction reprocessing poll-interval must be positive");
        }
        if (initialDelay.isNegative()) {
            throw new IllegalArgumentException("Event extraction reprocessing initial-delay must not be negative");
        }
    }

    private static String normalized(String value, String defaultValue, String property) {
        var normalized = value == null ? defaultValue : value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Event extraction reprocessing " + property + " must not be blank");
        }
        return normalized;
    }
}
