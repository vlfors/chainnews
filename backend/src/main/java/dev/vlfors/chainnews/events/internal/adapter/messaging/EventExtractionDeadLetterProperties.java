package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("chainnews.events.extraction.messaging.dead-letter")
record EventExtractionDeadLetterProperties(String topic, Integer maxAttempts) {

    private static final int DEFAULT_MAX_ATTEMPTS = 10;

    EventExtractionDeadLetterProperties {
        topic = topic == null ? "" : topic.strip();
        maxAttempts = maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
        if (maxAttempts < 1 || maxAttempts > 1_000) {
            throw new IllegalArgumentException("Event extraction dead-letter max-attempts must be between 1 and 1000");
        }
    }

    String resolvedTopic(String sourceTopic) {
        return topic.isEmpty() ? sourceTopic + ".DLT" : topic;
    }
}
