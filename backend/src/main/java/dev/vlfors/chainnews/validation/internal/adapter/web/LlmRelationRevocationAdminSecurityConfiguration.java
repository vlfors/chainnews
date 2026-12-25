package dev.vlfors.chainnews.validation.internal.adapter.web;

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
 * Revoking production edges changes authoritative state: HTTP Basic with the {@code RELATION_OPERATOR} role.
 * The chain matches only this path and runs before the application-wide one; CSRF does not apply to this
 * non-browser endpoint.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Profile("!prod & !production")
@ConditionalOnProperty(prefix = "chainnews.validation.llm-revocation-admin", name = "enabled", havingValue = "true")
class LlmRelationRevocationAdminSecurityConfiguration {
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    SecurityFilterChain llmRelationRevocationAdminSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(LlmRelationRevocationAdminController.PATH)
                .authorizeHttpRequests(authorize -> authorize.anyRequest().hasRole("RELATION_OPERATOR"))
                .httpBasic(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
