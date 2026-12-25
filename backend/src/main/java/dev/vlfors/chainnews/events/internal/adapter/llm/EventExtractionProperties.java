package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Provider-neutral runtime settings for event extraction.
 *
 * <p>{@code retries} means additional attempts after the first call. The
 * model is mandatory only when extraction is enabled, so the default
 * application can start without choosing a provider or model.</p>
 */
@ConfigurationProperties("chainnews.events.extraction")
public record EventExtractionProperties(Boolean enabled, String model, Duration timeout, Integer retries) {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    static final int DEFAULT_RETRIES = 2;

    public EventExtractionProperties {
        enabled = enabled != null && enabled;
        model = model == null ? "" : model.strip();
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        retries = retries == null ? DEFAULT_RETRIES : retries;

        if (enabled && model.isEmpty()) {
            throw new IllegalArgumentException("model must not be blank when event extraction is enabled");
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (retries < 0) {
            throw new IllegalArgumentException("retries must be greater than or equal to zero");
        }
    }
}
