package dev.vlfors.chainnews.events.internal.adapter.embedding;

import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class LocalOllamaEmbeddingModelConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class, LocalOllamaEmbeddingModelConfiguration.class)
            .withPropertyValues(
                    "spring.profiles.active=local",
                    "chainnews.events.embedding.enabled=true",
                    "chainnews.events.embedding.provider=ollama",
                    "chainnews.events.embedding.model=embed-test",
                    "chainnews.events.embedding.model-version=embed-test-v1",
                    "chainnews.events.embedding.expected-dimensions=4",
                    "chainnews.events.embedding.timeout=5s",
                    "spring.ai.ollama.base-url=http://127.0.0.1:11434");

    @Test
    void createsTheLocalEmbeddingModelWithoutCallingTheNetwork() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(EmbeddingModel.class);
            assertThat(context.getBean(EmbeddingModel.class)).isInstanceOf(OllamaEmbeddingModel.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventEmbeddingProperties.class)
    static class PropertiesConfiguration {}
}
