package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.events.resolution.reprocessing")
record EventReprocessingProperties(Boolean enabled, Integer batchSize, Duration pollInterval, Duration initialDelay) {

    EventReprocessingProperties {
        enabled = enabled != null && enabled;
        batchSize = batchSize == null ? 50 : batchSize;
        pollInterval = pollInterval == null ? Duration.ofMinutes(1) : pollInterval;
        initialDelay = initialDelay == null ? Duration.ofSeconds(30) : initialDelay;
        if (batchSize < 1 || batchSize > 1_000) {
            throw new IllegalArgumentException("Event reprocessing batch-size must be between 1 and 1000");
        }
        if (pollInterval.isZero() || pollInterval.isNegative()) {
            throw new IllegalArgumentException("Event reprocessing poll-interval must be positive");
        }
        if (initialDelay.isNegative()) {
            throw new IllegalArgumentException("Event reprocessing initial-delay must not be negative");
        }
    }
}
