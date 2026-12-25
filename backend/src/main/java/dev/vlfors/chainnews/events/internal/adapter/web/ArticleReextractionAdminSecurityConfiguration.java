package dev.vlfors.chainnews.events.internal.adapter.web;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The re-extraction endpoint spends money on LLM calls: it needs HTTP Basic with the
 * {@code EXTRACTION_OPERATOR} role. The chain matches only this path and runs before the
 * application-wide one; CSRF does not apply to this non-browser endpoint.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Profile("!prod & !production")
@ConditionalOnProperty(
        prefix = "chainnews.events.extraction",
        name = {"enabled", "reextraction-admin.enabled"},
        havingValue = "true")
class ArticleReextractionAdminSecurityConfiguration {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain articleReextractionAdminSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(
                        ArticleReextractionAdminController.PATH,
                        ArticleReextractionAdminController.PATH + "/propositions")
                .authorizeHttpRequests(authorize -> authorize.anyRequest().hasRole("EXTRACTION_OPERATOR"))
                .httpBasic(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
