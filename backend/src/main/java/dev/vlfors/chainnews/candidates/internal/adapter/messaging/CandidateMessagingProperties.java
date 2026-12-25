package dev.vlfors.chainnews.candidates.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.candidates.messaging")
record CandidateMessagingProperties(Duration retryDelay, Integer maxAttempts, String deadLetterTopic) {
    CandidateMessagingProperties {
        retryDelay = retryDelay == null ? Duration.ofSeconds(5) : retryDelay;
        maxAttempts = maxAttempts == null ? 10 : maxAttempts;
        deadLetterTopic = deadLetterTopic == null ? "" : deadLetterTopic.strip();
        if (retryDelay.isNegative() || retryDelay.isZero() || maxAttempts < 1 || maxAttempts > 1000) {
            throw new IllegalArgumentException("invalid candidate messaging retry configuration");
        }
    }

    String resolvedDeadLetterTopic(String sourceTopic) {
        return deadLetterTopic.isEmpty() ? sourceTopic + ".DLT" : deadLetterTopic;
    }
}
