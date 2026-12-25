package dev.vlfors.chainnews.events.internal.adapter.normalization;

import dev.vlfors.chainnews.events.internal.application.normalization.EventDescriptionNormalizer;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizer;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizeEventMention;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class EventMentionNormalizationConfiguration {

    @Bean
    EventDescriptionNormalizer eventDescriptionNormalizer() {
        return new EventDescriptionNormalizer();
    }

    @Bean
    EventMentionNormalizer eventMentionNormalizer(EventDescriptionNormalizer descriptionNormalizer) {
        return new EventMentionNormalizer(descriptionNormalizer, new EventTimeNormalizer());
    }

    @Bean
    NormalizeEventMention normalizeEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionNormalizationStore store,
            EventMentionNormalizer normalizer,
            EventMentionNormalizationDescriptor descriptor) {
        return new NormalizeEventMention(mentionReader, store, normalizer, descriptor);
    }
}
