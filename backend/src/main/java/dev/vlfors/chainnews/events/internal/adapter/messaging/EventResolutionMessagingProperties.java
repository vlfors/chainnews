package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.events.resolution.messaging")
record EventResolutionMessagingProperties(
        Boolean enabled, String topic, String consumerName, String processingVersion, Duration retryDelay) {

    private static final String DEFAULT_TOPIC = "event-mention.resolution-requested.v1";
    private static final String DEFAULT_CONSUMER = "event-mention-resolution-v1";
    private static final String DEFAULT_PROCESSING_VERSION = "event-mention-resolution-worker-v1";
    private static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(5);

    EventResolutionMessagingProperties {
        enabled = enabled == null || enabled;
        topic = normalized(topic, DEFAULT_TOPIC, "topic");
        consumerName = normalized(consumerName, DEFAULT_CONSUMER, "consumer-name");
        processingVersion = normalized(processingVersion, DEFAULT_PROCESSING_VERSION, "processing-version");
        retryDelay = retryDelay == null ? DEFAULT_RETRY_DELAY : retryDelay;
        if (retryDelay.isNegative() || retryDelay.isZero()) {
            throw new IllegalArgumentException("Event resolution retry-delay must be positive");
        }
    }

    private static String normalized(String value, String defaultValue, String property) {
        var normalized = value == null ? defaultValue : value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Event resolution " + property + " must not be blank");
        }
        return normalized;
    }
}
