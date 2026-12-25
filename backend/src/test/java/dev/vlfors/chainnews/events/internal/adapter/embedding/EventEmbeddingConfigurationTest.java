package dev.vlfors.chainnews.events.internal.adapter.embedding;

import dev.vlfors.chainnews.events.internal.application.embedding.EmbedEventMention;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingStore;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class EventEmbeddingConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(PaidCallGate.class, PaidCallGate::disabled)
            .withUserConfiguration(EventEmbeddingConfiguration.class, TestDependencies.class);

    @Test
    void doesNotCreateTheUseCaseWhenEmbeddingIsDisabled() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(EmbedEventMention.class));
    }

    @Test
    void createsTheUseCaseWhenEmbeddingIsEnabled() {
        contextRunner
                .withPropertyValues(
                        "chainnews.events.embedding.enabled=true",
                        "chainnews.events.embedding.provider=ollama",
                        "chainnews.events.embedding.model=embed-test",
                        "chainnews.events.embedding.model-version=embed-test-v1",
                        "chainnews.events.embedding.expected-dimensions=3",
                        "chainnews.events.embedding.timeout=5s")
                .run(context -> {
                    assertThat(context).hasSingleBean(EmbedEventMention.class);
                    assertThat(context.getBean(EventEmbeddingProperties.class)).satisfies(properties -> {
                        assertThat(properties.model()).isEqualTo("embed-test");
                        assertThat(properties.expectedDimensions()).isEqualTo(3);
                    });
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class TestDependencies {

        @Bean
        EmbeddingModel embeddingModel() {
            return mock(EmbeddingModel.class);
        }

        @Bean
        EventMentionNormalizationStore normalizationStore() {
            return mock(EventMentionNormalizationStore.class);
        }

        @Bean
        EventMentionNormalizationDescriptor normalizationDescriptor() {
            return new EventMentionNormalizationDescriptor(NormalizedEventMention.VERSION, "entity-resolution-test-v1");
        }

        @Bean
        EventMentionEmbeddingStore embeddingStore() {
            return mock(EventMentionEmbeddingStore.class);
        }
    }
}
