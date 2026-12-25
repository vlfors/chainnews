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

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Profile("!prod & !production")
@ConditionalOnProperty(prefix = "chainnews.validation.shadow-promotion-admin", name = "enabled", havingValue = "true")
class ShadowCausalDecisionAdminSecurityConfiguration {
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    SecurityFilterChain shadowCausalDecisionAdminSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(ShadowCausalDecisionAdminController.PATH)
                .authorizeHttpRequests(authorize -> authorize.anyRequest().hasRole("RELATION_OPERATOR"))
                .httpBasic(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
