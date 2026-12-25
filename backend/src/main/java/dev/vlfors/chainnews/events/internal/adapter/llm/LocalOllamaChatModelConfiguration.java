package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Local-only provider configuration. Provider classes deliberately remain in
 * the LLM adapter package and are exposed to the rest of the application only
 * through {@link ChatModel}.
 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !openrouter")
@ConditionalOnExpression(DefaultChatModelRoute.NEEDED)
class LocalOllamaChatModelConfiguration {

    private static final Duration RETRY_DELAY = Duration.ofMillis(250);

    @Bean
    @ConditionalOnMissingBean(ChatModel.class)
    ChatModel ollamaChatModel(
            EventExtractionProperties properties,
            @Value("${chainnews.causality.standard-model-route:}") String standardModel,
            @Value("${chainnews.causality.terra-model-route:${chainnews.causality.premium-model-route:}}")
                    String terraModel,
            @Value("${spring.ai.ollama.base-url:http://localhost:11434}") String baseUrl) {
        var defaultModel =
                DefaultChatModelRoute.select(properties.enabled(), properties.model(), standardModel, terraModel);
        var requestFactory = requestFactory(properties.timeout());
        var ollamaApi = OllamaApi.builder()
                .baseUrl(baseUrl)
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .responseErrorHandler(RetryUtils.DEFAULT_RESPONSE_ERROR_HANDLER)
                .build();

        return OllamaChatModel.builder()
                .ollamaApi(ollamaApi)
                .options(OllamaChatOptions.builder()
                        .model(defaultModel)
                        .temperature(0.0)
                        .format("json")
                        .build())
                .retryTemplate(retryTemplate(properties.retries()))
                .build();
    }

    static JdkClientHttpRequestFactory requestFactory(Duration timeout) {
        var httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        return requestFactory;
    }

    static RetryTemplate retryTemplate(int retries) {
        var retryPolicy = RetryPolicy.builder()
                .maxRetries(retries)
                .delay(RETRY_DELAY)
                .excludes(NonTransientAiException.class)
                .build();
        return new RetryTemplate(retryPolicy);
    }
}
