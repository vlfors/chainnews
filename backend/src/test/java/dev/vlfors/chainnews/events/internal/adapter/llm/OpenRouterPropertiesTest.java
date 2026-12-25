package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class OpenRouterPropertiesTest {

    @Test
    void normalizesTheEndpointAndRedactsTheApiKey() {
        var properties = new OpenRouterProperties("https://openrouter.ai/api/v1/", "test-secret");

        assertThat(properties.baseUrl()).isEqualTo("https://openrouter.ai/api/v1");
        assertThat(properties.toString()).contains("apiKey=<redacted>").doesNotContain("test-secret");
    }

    @Test
    void rejectsAMissingApiKey() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OpenRouterProperties(OpenRouterProperties.DEFAULT_BASE_URL, " "))
                .withMessage("apiKey must not be blank");
    }

    @Test
    void rejectsAnInsecureEndpoint() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OpenRouterProperties("http://openrouter.example/api/v1", "test-key"))
                .withMessageContaining("HTTPS endpoint");
    }
}
