package dev.vlfors.chainnews.events.internal.adapter.entity;

import dev.vlfors.chainnews.events.internal.application.entity.EntityNameNormalizer;
import dev.vlfors.chainnews.events.internal.application.entity.EntityNameSimilarity;
import dev.vlfors.chainnews.events.internal.application.entity.EntityRoleTypePolicy;
import dev.vlfors.chainnews.events.internal.application.entity.RegisterCanonicalEntity;
import dev.vlfors.chainnews.events.internal.application.entity.ResolveMentionEntities;
import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;
import dev.vlfors.chainnews.events.internal.application.port.CanonicalEntityRegistry;
import dev.vlfors.chainnews.events.internal.application.port.EntityResolutionStore;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EntityResolutionProperties.class)
class EntityResolutionConfiguration {

    @Bean
    EventMentionNormalizationDescriptor eventMentionNormalizationDescriptor(EntityResolutionProperties properties) {
        return new EventMentionNormalizationDescriptor(NormalizedEventMention.VERSION, properties.algorithmVersion());
    }

    @Bean
    EntityNameNormalizer entityNameNormalizer() {
        return new EntityNameNormalizer();
    }

    @Bean
    EntityNameSimilarity entityNameSimilarity() {
        return new EntityNameSimilarity();
    }

    @Bean
    EntityRoleTypePolicy entityRoleTypePolicy() {
        return new EntityRoleTypePolicy();
    }

    @Bean
    RegisterCanonicalEntity registerCanonicalEntity(CanonicalEntityRegistry registry, EntityNameNormalizer normalizer) {
        return new RegisterCanonicalEntity(registry, normalizer);
    }

    @Bean
    ResolveMentionEntities resolveMentionEntities(
            PersistedEventMentionReader mentionReader,
            EntityResolutionStore store,
            EntityNameNormalizer normalizer,
            EntityNameSimilarity similarity,
            EntityRoleTypePolicy roleTypePolicy,
            EntityResolutionProperties properties) {
        return new ResolveMentionEntities(
                mentionReader,
                store,
                normalizer,
                similarity,
                roleTypePolicy,
                properties.algorithmVersion(),
                properties.fuzzyThreshold(),
                properties.candidateLimit(),
                properties.catalogScanLimit());
    }
}
