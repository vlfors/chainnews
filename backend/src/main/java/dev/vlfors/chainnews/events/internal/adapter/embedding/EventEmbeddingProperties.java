package dev.vlfors.chainnews.events.internal.adapter.embedding;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Provider-neutral settings for event-mention embedding generation.
 */
@ConfigurationProperties("chainnews.events.embedding")
public record EventEmbeddingProperties(
        Boolean enabled,
        String provider,
        String model,
        String modelVersion,
        Integer expectedDimensions,
        Duration timeout) {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final Set<String> SUPPORTED_PROVIDERS = Set.of("ollama", "openrouter");

    public EventEmbeddingProperties {
        enabled = enabled != null && enabled;
        provider = normalize(provider).toLowerCase(Locale.ROOT);
        model = normalize(model);
        modelVersion = normalize(modelVersion);
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;

        if (enabled && !SUPPORTED_PROVIDERS.contains(provider)) {
            throw new IllegalArgumentException("provider must be ollama or openrouter when embedding is enabled");
        }
        if (enabled && model.isEmpty()) {
            throw new IllegalArgumentException("model must not be blank when embedding is enabled");
        }
        if (modelVersion.isEmpty()) {
            modelVersion = model;
        }
        if (enabled && modelVersion.isEmpty()) {
            throw new IllegalArgumentException("modelVersion must not be blank when embedding is enabled");
        }
        if (expectedDimensions != null && expectedDimensions <= 0) {
            throw new IllegalArgumentException("expectedDimensions must be positive when configured");
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
    }

    private static String normalize(String value) {
        return Objects.requireNonNullElse(value, "").strip();
    }
}
