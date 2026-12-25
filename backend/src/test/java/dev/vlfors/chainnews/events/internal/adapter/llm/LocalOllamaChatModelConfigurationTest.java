package dev.vlfors.chainnews.events.internal.adapter.llm;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class LocalOllamaChatModelConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class, LocalOllamaChatModelConfiguration.class)
            .withPropertyValues(
                    "spring.profiles.active=local",
                    "chainnews.events.extraction.enabled=true",
                    "chainnews.events.extraction.model=qwen-test:1b",
                    "chainnews.events.extraction.timeout=5s",
                    "chainnews.events.extraction.retries=0",
                    "spring.ai.ollama.base-url=http://127.0.0.1:11434");

    @Test
    void createsTheLocalProviderWithoutCallingTheNetwork() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChatModel.class);
            assertThat(context.getBean(ChatModel.class))
                    .isInstanceOf(OllamaChatModel.class)
                    .satisfies(
                            model -> assertThat(model.getOptions().getModel()).isEqualTo("qwen-test:1b"));
        });
    }

    @Test
    void createsLocalProviderForAdjudicationWhenExtractionIsDisabled() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.extraction.enabled=false",
                        "chainnews.events.extraction.model=",
                        "chainnews.causality.adjudication-enabled=true",
                        "chainnews.causality.terra-model-route=qwen-terra:latest")
                .run(context -> assertThat(
                                context.getBean(ChatModel.class).getOptions().getModel())
                        .isEqualTo("qwen-terra:latest"));
    }

    @Test
    void retriesTransientAiFailuresUsingTheConfiguredAdditionalAttempts() {
        var attempts = new AtomicInteger();
        var retryTemplate = LocalOllamaChatModelConfiguration.retryTemplate(2);

        var result = retryTemplate.invoke(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientAiException("transient test failure");
            }
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void doesNotRetryNonTransientAiFailures() {
        var attempts = new AtomicInteger();
        var retryTemplate = LocalOllamaChatModelConfiguration.retryTemplate(2);

        assertThatExceptionOfType(NonTransientAiException.class)
                .isThrownBy(() -> retryTemplate.invoke(() -> {
                    attempts.incrementAndGet();
                    throw new NonTransientAiException("invalid request");
                }));
        assertThat(attempts).hasValue(1);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EventExtractionProperties.class)
    static class PropertiesConfiguration {}
}
