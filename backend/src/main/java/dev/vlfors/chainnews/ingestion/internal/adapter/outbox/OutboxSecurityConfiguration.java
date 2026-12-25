package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Profile("!prod & !production")
class OutboxSecurityConfiguration {

    private static final String REQUEUE_PATH = "/api/v1/admin/outbox-events/*/requeue";
    private static final String INGESTION_PATH = "/api/v1/ingestion/**";
    private static final String MANUAL_ARTICLE_PATH = "/api/v1/articles";

    @Bean
    SecurityFilterChain outboxSecurityFilterChain(HttpSecurity http, OutboxProperties properties) throws Exception {
        http.authorizeHttpRequests(authorize -> {
            if (properties.requeueEnabled()) {
                authorize.requestMatchers(HttpMethod.POST, REQUEUE_PATH).hasRole("OUTBOX_OPERATOR");
            }
            authorize.anyRequest().permitAll();
        });
        http.httpBasic(Customizer.withDefaults());
        http.csrf(csrf -> csrf.ignoringRequestMatchers(REQUEUE_PATH, INGESTION_PATH, MANUAL_ARTICLE_PATH));
        return http.build();
    }
}
