package dev.vlfors.chainnews.causality.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.causality.messaging")
record CausalityMessagingProperties(Duration retryDelay, Integer maxAttempts, String deadLetterSuffix) {
    CausalityMessagingProperties {
        retryDelay = retryDelay == null ? Duration.ofSeconds(5) : retryDelay;
        maxAttempts = maxAttempts == null ? 10 : maxAttempts;
        deadLetterSuffix = deadLetterSuffix == null || deadLetterSuffix.isBlank() ? ".DLT" : deadLetterSuffix.strip();
        if (retryDelay.isNegative() || retryDelay.isZero() || maxAttempts < 1 || maxAttempts > 1000) {
            throw new IllegalArgumentException("invalid causality messaging retry configuration");
        }
    }
}
