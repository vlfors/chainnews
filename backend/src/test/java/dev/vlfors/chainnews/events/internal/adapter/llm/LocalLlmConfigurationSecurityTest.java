package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class LocalLlmConfigurationSecurityTest {

    @Test
    void localOllamaProfileContainsNoCredentialSettings() throws IOException {
        var resource = getClass().getClassLoader().getResourceAsStream("application-local.yaml");
        assertThat(resource).isNotNull();

        try (resource) {
            var yaml = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(yaml).doesNotContainPattern("(?i)(api[-_]?key|access[-_]?token|secret|password)");
        }
    }

    @Test
    void openRouterProfileContainsOnlyAnEnvironmentPlaceholderForTheKey() throws IOException {
        var resource = getClass().getClassLoader().getResourceAsStream("application-openrouter.yaml");
        assertThat(resource).isNotNull();

        try (resource) {
            var yaml = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(yaml)
                    .contains("${CHAINNEWS_OPENROUTER_API_KEY:}")
                    .contains("premium-model-route: ${CHAINNEWS_CAUSALITY_PREMIUM_MODEL:openai/gpt-5.6-luna}")
                    .doesNotContainPattern("sk-or-v1-[A-Za-z0-9]+")
                    .doesNotContain("test-secret");
        }
    }
}
