package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provider-neutral composition root for the LLM event extraction adapter.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EventExtractionProperties.class)
class EventExtractionConfiguration {

    @Bean
    @ConditionalOnMissingBean(EventExtractor.class)
    @ConditionalOnProperty(prefix = "chainnews.events.extraction", name = "enabled", havingValue = "true")
    EventExtractor eventExtractor(
            ChatModel chatModel,
            EventExtractionPromptFactory promptFactory,
            EventExtractionResponseDecoder responseDecoder,
            RequiredRoleRepairPromptFactory repairPromptFactory,
            RequiredRoleRepairResponseDecoder repairResponseDecoder,
            EventExtractionProperties properties,
            PaidCallGate paidCalls) {
        return new SpringAiEventExtractor(
                chatModel,
                promptFactory,
                responseDecoder,
                repairPromptFactory,
                repairResponseDecoder,
                properties.model(),
                paidCalls);
    }
}
