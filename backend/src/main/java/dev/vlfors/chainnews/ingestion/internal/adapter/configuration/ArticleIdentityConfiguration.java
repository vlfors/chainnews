package dev.vlfors.chainnews.ingestion.internal.adapter.configuration;

import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ArticleIdentityConfiguration {

    @Bean
    ArticleIdentityPolicy articleIdentityPolicy() {
        return new ArticleIdentityPolicy();
    }
}
