package dev.vlfors.chainnews.events.internal.adapter.knowledge;

import dev.vlfors.chainnews.events.knowledgehypotheses.VerifiedKnowledgeReader;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class KnowledgeHypothesisConfiguration {
    @Bean
    @ConditionalOnMissingBean(VerifiedKnowledgeReader.class)
    VerifiedKnowledgeReader disabledVerifiedKnowledgeReader() {
        return VerifiedKnowledgeReader.NONE;
    }
}
