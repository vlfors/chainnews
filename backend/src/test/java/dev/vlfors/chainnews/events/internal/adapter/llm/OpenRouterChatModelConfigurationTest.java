package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class OpenRouterChatModelConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class, OpenRouterChatModelConfiguration.class)
            .withPropertyValues(
                    "spring.profiles.active=openrouter",
                    "chainnews.events.extraction.enabled=true",
                    "chainnews.events.extraction.model=test/model-v1",
                    "chainnews.events.extraction.timeout=7s",
                    "chainnews.events.extraction.retries=1",
                    "chainnews.openrouter.base-url=https://example.test/v1/",
                    "chainnews.openrouter.api-key=test-key");

    @Test
    void createsAnOpenAiCompatibleModelWithoutCallingTheNetwork() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChatModel.class);
            assertThat(context.getBean(ChatModel.class))
                    .isInstanceOfSatisfying(
                            OpenAiChatModel.class,
                            model -> assertThat(model.getOptions()).satisfies(options -> {
                                assertThat(options.getBaseUrl()).isEqualTo("https://example.test/v1");
                                assertThat(options.getModel()).isEqualTo("test/model-v1");
                                assertThat(options.getTemperature()).isZero();
                                assertThat(options.getTimeout()).isEqualTo(Duration.ofSeconds(7));
                                assertThat(options.getMaxRetries()).isEqualTo(1);
                                assertThat(options.getResponseFormat().getType())
                                        .isEqualTo(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT);
                            }));
        });
    }

    @Test
    void createsProviderForAdjudicationWhenExtractionIsDisabled() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.extraction.enabled=false",
                        "chainnews.events.extraction.model=",
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.terra-model-route=test/terra-v1")
                .run(context -> assertThat(
                                context.getBean(ChatModel.class).getOptions().getModel())
                        .isEqualTo("test/terra-v1"));
    }

    @Test
    void createsProviderForLunaAnalysisWhenOnlyTheStandardRouteIsSet() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.extraction.enabled=false",
                        "chainnews.events.extraction.model=",
                        "chainnews.causality.standard-model-route=test/luna-v1")
                .run(context -> assertThat(
                                context.getBean(ChatModel.class).getOptions().getModel())
                        .isEqualTo("test/luna-v1"));
    }

    @Test
    void lunaRouteIsTheDefaultOverTerraWhenExtractionIsDisabled() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.extraction.enabled=false",
                        "chainnews.events.extraction.model=",
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.standard-model-route=test/luna-v1",
                        "chainnews.causality.terra-model-route=test/terra-v1")
                .run(context -> assertThat(
                                context.getBean(ChatModel.class).getOptions().getModel())
                        .isEqualTo("test/luna-v1"));
    }

    @Test
    void noProviderWhenNothingNeedsIt() {
        contextRunner
                .withPropertyValues("chainnews.events.extraction.enabled=false", "chainnews.events.extraction.model=")
                .run(context -> assertThat(context).doesNotHaveBean(ChatModel.class));
    }

    @Test
    void failsFastWithTheVariablesToSetWhenNoDefaultModelIsConfigured() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.extraction.enabled=false",
                        "chainnews.events.extraction.model=",
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.terra-model-route=",
                        "chainnews.causality.premium-model-route=")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .hasStackTraceContaining("CHAINNEWS_CAUSALITY_STANDARD_MODEL"));
    }

    @Test
    void failsFastWhenTheApiKeyIsMissing() {
        contextRunner
                .withPropertyValues("chainnews.openrouter.api-key=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventExtractionProperties.class)
    static class PropertiesConfiguration {}
}
