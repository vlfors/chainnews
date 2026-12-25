package dev.vlfors.chainnews.events.internal.adapter.embedding;

import dev.vlfors.chainnews.events.internal.adapter.llm.OpenRouterProperties;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("openrouter & !local")
@ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(OpenRouterProperties.class)
class OpenRouterEmbeddingModelConfiguration {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel openRouterEmbeddingModel(EventEmbeddingProperties embedding, OpenRouterProperties openRouter) {
        if (!"openrouter".equals(embedding.provider())) {
            throw new IllegalArgumentException("OpenRouter profile requires embedding provider openrouter");
        }
        var options = OpenAiEmbeddingOptions.builder()
                .baseUrl(openRouter.baseUrl())
                .apiKey(openRouter.apiKey())
                .model(embedding.model())
                .timeout(embedding.timeout())
                .build();

        return OpenAiEmbeddingModel.builder().options(options).build();
    }
}
