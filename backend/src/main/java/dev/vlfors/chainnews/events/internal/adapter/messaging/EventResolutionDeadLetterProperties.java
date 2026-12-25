package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("chainnews.events.resolution.messaging.dead-letter")
record EventResolutionDeadLetterProperties(String topic, Integer maxAttempts) {

    private static final int DEFAULT_MAX_ATTEMPTS = 10;

    EventResolutionDeadLetterProperties {
        topic = topic == null ? "" : topic.strip();
        maxAttempts = maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
        if (maxAttempts < 1 || maxAttempts > 1_000) {
            throw new IllegalArgumentException("Event resolution dead-letter max-attempts must be between 1 and 1000");
        }
    }

    String resolvedTopic(String sourceTopic) {
        return topic.isEmpty() ? sourceTopic + ".DLT" : topic;
    }
}
