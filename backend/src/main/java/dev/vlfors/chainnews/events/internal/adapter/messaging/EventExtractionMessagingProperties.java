package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.events.extraction.messaging")
record EventExtractionMessagingProperties(String topic, String consumerName, Duration retryDelay) {

    private static final String DEFAULT_TOPIC = "news.received";
    private static final String DEFAULT_CONSUMER = "article-event-extraction-v1";
    private static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(5);

    EventExtractionMessagingProperties {
        topic = normalized(topic, DEFAULT_TOPIC, "topic");
        consumerName = normalized(consumerName, DEFAULT_CONSUMER, "consumer-name");
        retryDelay = retryDelay == null ? DEFAULT_RETRY_DELAY : retryDelay;
        if (retryDelay.isZero() || retryDelay.isNegative()) {
            throw new IllegalArgumentException("Event extraction retry-delay must be positive");
        }
    }

    private static String normalized(String value, String defaultValue, String property) {
        var normalized = value == null ? defaultValue : value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Event extraction " + property + " must not be blank");
        }
        return normalized;
    }
}
