package dev.vlfors.chainnews.validation.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.validation.messaging")
record ValidationMessagingProperties(Duration retryDelay, Integer maxAttempts, String deadLetterSuffix) {
    ValidationMessagingProperties {
        retryDelay = retryDelay == null ? Duration.ofSeconds(5) : retryDelay;
        maxAttempts = maxAttempts == null ? 10 : maxAttempts;
        deadLetterSuffix = deadLetterSuffix == null || deadLetterSuffix.isBlank() ? ".DLT" : deadLetterSuffix.strip();
        if (retryDelay.isNegative() || retryDelay.isZero() || maxAttempts < 1 || maxAttempts > 1000) {
            throw new IllegalArgumentException("invalid validation messaging retry configuration");
        }
    }
}
