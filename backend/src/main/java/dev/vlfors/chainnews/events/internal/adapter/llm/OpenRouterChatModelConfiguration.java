package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;

/**
 * OpenAI-compatible transport configuration for OpenRouter.
 *
 * <p>The OpenAI-specific Spring AI classes are transport implementation
 * details and remain confined to the LLM adapter. The application receives
 * only the portable {@link ChatModel} interface.</p>
 */
@Configuration(proxyBeanMethods = false)
@Profile("openrouter & !local")
@ConditionalOnExpression(DefaultChatModelRoute.NEEDED)
@EnableConfigurationProperties(OpenRouterProperties.class)
class OpenRouterChatModelConfiguration {

    ChatModel openRouterChatModel(EventExtractionProperties extraction, OpenRouterProperties openRouter) {
        return openRouterChatModel(extraction, openRouter, "", extraction.model(), false);
    }

    @Bean
    @ConditionalOnMissingBean(ChatModel.class)
    ChatModel openRouterChatModel(
            EventExtractionProperties extraction,
            OpenRouterProperties openRouter,
            @Value("${chainnews.causality.standard-model-route:}") String standardModel,
            @Value("${chainnews.causality.terra-model-route:${chainnews.causality.premium-model-route:}}")
                    String terraModel,
            @Value("${chainnews.paid-budget.enabled:false}") boolean paidBudgetEnabled) {
        var defaultModel =
                DefaultChatModelRoute.select(extraction.enabled(), extraction.model(), standardModel, terraModel);
        var options = OpenAiChatOptions.builder()
                .baseUrl(openRouter.baseUrl())
                .apiKey(openRouter.apiKey())
                .model(defaultModel)
                .temperature(0.0)
                .timeout(extraction.timeout())
                // REL-91 must see every physical attempt. Workflow redrive owns retries while its ledger is active.
                .maxRetries(paidBudgetEnabled ? 0 : extraction.retries())
                .responseFormat(OpenAiChatModel.ResponseFormat.builder()
                        .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT)
                        .build())
                .build();

        return OpenAiChatModel.builder().options(options).build();
    }
}
