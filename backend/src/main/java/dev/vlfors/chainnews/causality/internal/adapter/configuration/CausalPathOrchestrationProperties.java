package dev.vlfors.chainnews.causality.internal.adapter.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.causality.mediated-path-orchestration")
record CausalPathOrchestrationProperties(
        Boolean enabled, Duration lease, Duration retryDelay, Integer maxAttempts, Integer maxCyclesPerTick) {
    CausalPathOrchestrationProperties {
        enabled = enabled != null && enabled;
        lease = lease == null ? Duration.ofMinutes(10) : lease;
        retryDelay = retryDelay == null ? Duration.ofSeconds(10) : retryDelay;
        maxAttempts = maxAttempts == null ? 3 : maxAttempts;
        maxCyclesPerTick = maxCyclesPerTick == null ? 8 : maxCyclesPerTick;
        if (lease.isZero()
                || lease.isNegative()
                || retryDelay.isZero()
                || retryDelay.isNegative()
                || maxAttempts <= 0
                || maxCyclesPerTick <= 0
                || maxCyclesPerTick > 100) {
            throw new IllegalArgumentException("invalid mediated path orchestration configuration");
        }
    }
}
