package dev.vlfors.chainnews.events.internal.adapter.persistence;

import dev.vlfors.chainnews.events.internal.application.resolution.aggregation.CanonicalConstraintAggregator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Makes canonical constraint maintenance available independently of embeddings. */
@Configuration(proxyBeanMethods = false)
class CanonicalConstraintAggregationConfiguration {

    @Bean
    CanonicalConstraintAggregator canonicalConstraintAggregator() {
        return new CanonicalConstraintAggregator();
    }
}
