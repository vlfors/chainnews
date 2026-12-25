package dev.vlfors.chainnews.events.internal.adapter.embedding;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

@Configuration(proxyBeanMethods = false)
@Profile("local & !openrouter")
@ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
class LocalOllamaEmbeddingModelConfiguration {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel ollamaEmbeddingModel(
            EventEmbeddingProperties properties,
            @Value("${spring.ai.ollama.base-url:http://localhost:11434}") String baseUrl) {
        requireProvider(properties, "ollama");
        var httpClient =
                HttpClient.newBuilder().connectTimeout(properties.timeout()).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.timeout());
        var ollamaApi = OllamaApi.builder()
                .baseUrl(baseUrl)
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .responseErrorHandler(RetryUtils.DEFAULT_RESPONSE_ERROR_HANDLER)
                .build();

        return OllamaEmbeddingModel.builder()
                .ollamaApi(ollamaApi)
                .options(OllamaEmbeddingOptions.builder()
                        .model(properties.model())
                        .build())
                .build();
    }

    private static void requireProvider(EventEmbeddingProperties properties, String expected) {
        if (!expected.equals(properties.provider())) {
            throw new IllegalArgumentException("Local profile requires embedding provider " + expected);
        }
    }
}
