package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.port.CausalProviderRouteAttemptStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Builds the Groq -> Cloudflare routes; the shared OpenRouter model is appended by the factory. */
@Configuration(proxyBeanMethods = false)
@Profile("openrouter & !local")
@ConditionalOnProperty(prefix = "chainnews.causality.terra-routing", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(TerraModelRoutingProperties.class)
class TerraModelRoutingConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(TerraModelRoutingConfiguration.class);

    @Bean
    TerraRoutingChatModelFactory terraRoutingChatModelFactory(
            TerraModelRoutingProperties properties,
            ObjectProvider<CausalProviderRouteAttemptStore> attempts,
            ObjectProvider<CausalityClock> clock,
            PaidCallGate paidCalls) {
        var routes = new ArrayList<TerraRoutingChatModel.Route>();
        if (properties.groqConfigured()) {
            routes.add(route(
                    "groq",
                    properties.groqBaseUrl(),
                    properties.groqApiKey(),
                    properties.requiredGroqModel(),
                    properties));
        }
        if (properties.cloudflareConfigured()) {
            routes.add(route(
                    "cloudflare",
                    properties.cloudflareApiBaseUrl(),
                    properties.cloudflareApiToken(),
                    properties.requiredCloudflareModel(),
                    properties));
        } else if (properties.cloudflarePartiallyConfigured()) {
            LOG.warn(
                    "Cloudflare Terra route skipped: both CHAINNEWS_CF_ACCOUNT_ID and CHAINNEWS_CF_API_TOKEN are required");
        }
        return new TerraRoutingChatModelFactory(
                routes,
                properties.requiredOpenrouterModel(),
                attempts.getIfAvailable(CausalProviderRouteAttemptStore::noop),
                clock.getIfAvailable(() -> Instant::now),
                paidCalls);
    }

    private static TerraRoutingChatModel.Route route(
            String provider, String baseUrl, String apiKey, String model, TerraModelRoutingProperties properties) {
        var options = OpenAiChatOptions.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .model(model)
                .temperature(0.0)
                .timeout(properties.timeout())
                // Fail over to the next provider instead of retrying the same exhausted quota.
                .maxRetries(0)
                .responseFormat(OpenAiChatModel.ResponseFormat.builder()
                        .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT)
                        .build())
                .build();
        return new TerraRoutingChatModel.Route(
                provider, OpenAiChatModel.builder().options(options).build(), model);
    }

    static final class TerraRoutingChatModelFactory {
        private final List<TerraRoutingChatModel.Route> routes;
        private final String openrouterModel;
        private final CausalProviderRouteAttemptStore attempts;
        private final CausalityClock clock;
        private final PaidCallGate paidCalls;

        TerraRoutingChatModelFactory(
                List<TerraRoutingChatModel.Route> routes,
                String openrouterModel,
                CausalProviderRouteAttemptStore attempts,
                CausalityClock clock,
                PaidCallGate paidCalls) {
            this.routes = List.copyOf(routes);
            this.openrouterModel = openrouterModel;
            this.attempts = attempts;
            this.clock = clock;
            this.paidCalls = paidCalls;
        }

        ChatModel wrap(
                ChatModel sharedModel,
                String terraModel,
                double inputCostPerMillionUsd,
                double outputCostPerMillionUsd) {
            return new TerraRoutingChatModel(
                    sharedModel,
                    terraModel,
                    routes,
                    openrouterModel,
                    attempts,
                    clock,
                    inputCostPerMillionUsd,
                    outputCostPerMillionUsd,
                    paidCalls);
        }
    }
}
