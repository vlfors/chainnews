package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class EventExtractionConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(PaidCallGate.class, PaidCallGate::disabled)
            .withUserConfiguration(EventExtractionConfiguration.class, TestDependencies.class);

    @Test
    void doesNotCreateAnExtractorWhenDisabled() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(EventExtractor.class));
    }

    @Test
    void createsAnExtractorFromANeutralChatModelWhenEnabled() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.extraction.enabled=true",
                        "chainnews.events.extraction.model=test-model-v2",
                        "chainnews.events.extraction.timeout=15s",
                        "chainnews.events.extraction.retries=1")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventExtractor.class);
                    assertThat(context.getBean(EventExtractor.class).metadata())
                            .satisfies(metadata -> assertThat(metadata.model()).isEqualTo("test-model-v2"));
                    assertThat(context.getBean(EventExtractionProperties.class)).satisfies(properties -> {
                        assertThat(properties.enabled()).isTrue();
                        assertThat(properties.timeout()).hasSeconds(15);
                        assertThat(properties.retries()).isEqualTo(1);
                    });
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class TestDependencies {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        EventExtractionPromptFactory promptFactory(ObjectMapper objectMapper) {
            return new EventExtractionPromptFactory(objectMapper);
        }

        @Bean
        EventExtractionJsonSchemaValidator schemaValidator(ObjectMapper objectMapper) {
            return new EventExtractionJsonSchemaValidator(objectMapper);
        }

        @Bean
        EventExtractionResponseDecoder responseDecoder(
                EventExtractionJsonSchemaValidator schemaValidator, ObjectMapper objectMapper) {
            return new EventExtractionResponseDecoder(schemaValidator, objectMapper);
        }

        @Bean
        RequiredRoleRepairPromptFactory repairPromptFactory(
                ObjectMapper objectMapper, EventExtractionPromptFactory promptFactory) {
            return new RequiredRoleRepairPromptFactory(objectMapper, promptFactory);
        }

        @Bean
        RequiredRoleRepairResponseDecoder repairResponseDecoder(ObjectMapper objectMapper) {
            return new RequiredRoleRepairResponseDecoder(objectMapper);
        }

        @Bean
        ChatModel chatModel() {
            return new ChatModel() {
                @Override
                public ChatResponse call(Prompt prompt) {
                    throw new UnsupportedOperationException("not called");
                }

                @Override
                public ChatOptions getOptions() {
                    return ChatOptions.builder().model("ignored-model").build();
                }
            };
        }
    }
}
