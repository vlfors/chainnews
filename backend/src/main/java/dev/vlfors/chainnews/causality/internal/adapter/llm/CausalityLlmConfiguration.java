package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.adapter.configuration.CausalityProperties;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityTelemetry;
import dev.vlfors.chainnews.causality.internal.application.port.CausalModelReviewCallStore;
import dev.vlfors.chainnews.causality.internal.application.port.CausalityClock;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;

import java.util.function.Supplier;

/** Composition root of the provider adapter; Spring AI types stay inside this package. */
@Configuration(proxyBeanMethods = false)
class CausalityLlmConfiguration {
    @Bean
    CausalPromptResources causalPromptResources() {
        return CausalPromptResources.load();
    }

    @Bean
    LlmCausalRelationAnalyzer llmCausalRelationAnalyzer(
            ObjectProvider<ChatModel> chatModel,
            CausalPromptResources resources,
            ObjectMapper objectMapper,
            CausalityProperties properties,
            PaidCallGate paidCalls) {
        return new LlmCausalRelationAnalyzer(
                chatModel::getObject,
                resources,
                new CausalPromptRenderer(resources, objectMapper),
                new CausalResponseDecoder(objectMapper),
                properties.provider(),
                properties.standardModelRoute(),
                properties.premiumModelRoute(),
                properties.routingPolicyVersion(),
                properties.repairAttempts(),
                properties.analysisCallTimeout(),
                paidCalls);
    }

    @Bean
    CausalModelAvailability causalModelAvailability(ObjectProvider<ChatModel> chatModel) {
        return () -> chatModel.getIfAvailable() != null;
    }

    @Bean
    LlmCausalModelAdjudicator llmCausalModelAdjudicator(
            ObjectProvider<ChatModel> chatModel,
            ObjectProvider<TerraModelRoutingConfiguration.TerraRoutingChatModelFactory> terraRouting,
            ObjectMapper objectMapper,
            CausalityProperties properties,
            CausalityTelemetry telemetry,
            CausalModelReviewCallStore calls,
            CausalityClock clock,
            PaidCallGate paidCalls,
            @Value("${chainnews.causality.final-verdict-v2-enabled:false}") boolean finalVerdictV2) {
        var resources = finalVerdictV2 ? CausalModelReviewResources.loadFinal() : CausalModelReviewResources.load();
        Supplier<ChatModel> reviewModel = () -> {
            var sharedModel = chatModel.getObject();
            var routing = terraRouting.getIfAvailable();
            return routing == null || properties.terraModelRoute().isBlank()
                    ? sharedModel
                    : routing.wrap(
                            sharedModel,
                            properties.terraModelRoute(),
                            properties.terraInputCostPerMillionUsd(),
                            properties.terraOutputCostPerMillionUsd());
        };
        return new LlmCausalModelAdjudicator(
                chatModel::getObject,
                reviewModel,
                resources,
                objectMapper,
                properties.terraModelRoute(),
                properties.solModelRoute(),
                telemetry,
                properties.terraInputCostPerMillionUsd(),
                properties.terraOutputCostPerMillionUsd(),
                properties.solInputCostPerMillionUsd(),
                properties.solOutputCostPerMillionUsd(),
                calls,
                clock,
                properties.reviewCallTimeout(),
                paidCalls);
    }
}
