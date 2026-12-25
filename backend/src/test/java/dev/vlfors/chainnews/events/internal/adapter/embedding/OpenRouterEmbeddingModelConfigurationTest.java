package dev.vlfors.chainnews.events.internal.adapter.embedding;

import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class OpenRouterEmbeddingModelConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class, OpenRouterEmbeddingModelConfiguration.class)
            .withPropertyValues(
                    "spring.profiles.active=openrouter",
                    "chainnews.events.embedding.enabled=true",
                    "chainnews.events.embedding.provider=openrouter",
                    "chainnews.events.embedding.model=vendor/embed-v1",
                    "chainnews.events.embedding.model-version=vendor/embed-v1",
                    "chainnews.events.embedding.expected-dimensions=1024",
                    "chainnews.events.embedding.timeout=7s",
                    "chainnews.openrouter.base-url=https://example.test/v1/",
                    "chainnews.openrouter.api-key=test-key");

    @Test
    void createsAnOpenAiCompatibleEmbeddingModelWithoutCallingTheNetwork() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(EmbeddingModel.class);
            assertThat(context.getBean(EmbeddingModel.class))
                    .isInstanceOfSatisfying(
                            OpenAiEmbeddingModel.class,
                            model -> assertThat(model.getOptions()).satisfies(options -> {
                                assertThat(options.getBaseUrl()).isEqualTo("https://example.test/v1");
                                assertThat(options.getModel()).isEqualTo("vendor/embed-v1");
                                assertThat(options.getTimeout()).isEqualTo(Duration.ofSeconds(7));
                            }));
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventEmbeddingProperties.class)
    static class PropertiesConfiguration {}
}
