package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.graph.messaging")
record GraphMessagingProperties(Duration retryDelay, int maxAttempts, String deadLetterSuffix) {
    GraphMessagingProperties {
        if (retryDelay == null) retryDelay = Duration.ofSeconds(5);
        if (maxAttempts <= 0) maxAttempts = 10;
        if (deadLetterSuffix == null || deadLetterSuffix.isBlank()) deadLetterSuffix = ".dlt";
    }
}
