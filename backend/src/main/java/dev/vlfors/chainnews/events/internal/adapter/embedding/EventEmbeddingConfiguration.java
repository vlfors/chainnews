package dev.vlfors.chainnews.events.internal.adapter.embedding;

import dev.vlfors.chainnews.events.internal.application.embedding.EmbedEventMention;
import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionRepresentationBuilder;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingGenerator;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionEmbeddingStore;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.llmbudget.admission.PaidCallGate;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EventEmbeddingProperties.class)
@ConditionalOnProperty(prefix = "chainnews.events.embedding", name = "enabled", havingValue = "true")
class EventEmbeddingConfiguration {

    @Bean
    EventMentionRepresentationBuilder eventMentionRepresentationBuilder() {
        return new EventMentionRepresentationBuilder();
    }

    @Bean
    EventMentionEmbeddingGenerator eventMentionEmbeddingGenerator(
            EmbeddingModel embeddingModel, EventEmbeddingProperties properties, PaidCallGate paidCalls) {
        return new SpringAiEventMentionEmbeddingGenerator(embeddingModel, properties, paidCalls);
    }

    @Bean
    EmbedEventMention embedEventMention(
            EventMentionNormalizationStore normalizationStore,
            EventMentionNormalizationDescriptor normalizationDescriptor,
            EventMentionRepresentationBuilder representationBuilder,
            EventMentionEmbeddingGenerator generator,
            EventMentionEmbeddingStore store) {
        return new EmbedEventMention(
                normalizationStore, normalizationDescriptor, representationBuilder, generator, store);
    }
}
