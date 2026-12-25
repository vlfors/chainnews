package dev.vlfors.chainnews.events.internal.adapter.embedding;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventEmbeddingPropertiesTest {

    @Test
    void suppliesSafeDefaultsWhileEmbeddingIsDisabled() {
        var properties = new EventEmbeddingProperties(null, null, null, null, null, null);

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.provider()).isEmpty();
        assertThat(properties.model()).isEmpty();
        assertThat(properties.modelVersion()).isEmpty();
        assertThat(properties.expectedDimensions()).isNull();
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void normalizesConfigurationWithoutChangingCaseSensitiveModelIds() {
        var properties =
                new EventEmbeddingProperties(true, " OLLAMA ", " Vendor/Embed-V1 ", " ", 768, Duration.ofSeconds(12));

        assertThat(properties.provider()).isEqualTo("ollama");
        assertThat(properties.model()).isEqualTo("Vendor/Embed-V1");
        assertThat(properties.modelVersion()).isEqualTo("Vendor/Embed-V1");
        assertThat(properties.expectedDimensions()).isEqualTo(768);
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(12));
    }

    @Test
    void requiresSupportedProviderAndModelWhenEnabled() {
        assertThatIllegalArgumentException()
                .isThrownBy(
                        () -> new EventEmbeddingProperties(true, "unknown", "model", null, null, Duration.ofSeconds(1)))
                .withMessage("provider must be ollama or openrouter when embedding is enabled");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventEmbeddingProperties(true, "ollama", " ", null, null, Duration.ofSeconds(1)))
                .withMessage("model must not be blank when embedding is enabled");
    }

    @Test
    void rejectsInvalidDimensionsAndTimeout() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventEmbeddingProperties(false, null, null, null, 0, Duration.ofSeconds(1)))
                .withMessage("expectedDimensions must be positive when configured");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new EventEmbeddingProperties(false, null, null, null, null, Duration.ZERO))
                .withMessage("timeout must be positive");
    }
}
