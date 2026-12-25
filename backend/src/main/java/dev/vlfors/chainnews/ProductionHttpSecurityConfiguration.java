package dev.vlfors.chainnews;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Profile({"prod", "production"})
public class ProductionHttpSecurityConfiguration {
    private static final String UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String[] READS = {
        "/api/v1/events",
        "/api/v1/chains",
        "/api/v1/chains/{chainId:" + UUID + "}",
        "/api/v1/events/{eventId:" + UUID + "}/chains"
    };

    @Bean
    SecurityFilterChain productionHttpSecurity(
            HttpSecurity http, Environment environment, @Value("${chainnews.query.enabled:false}") boolean queryEnabled)
            throws Exception {
        http.authorizeHttpRequests(authorize -> {
            if (queryEnabled) {
                authorize.requestMatchers(HttpMethod.GET, READS).permitAll();
                authorize.requestMatchers(HttpMethod.HEAD, READS).permitAll();
            }
            authorize.requestMatchers(request -> localReadiness(request, environment))
                    .permitAll();
            authorize.anyRequest().denyAll();
        });
        http.requestCache(cache -> cache.disable());
        return http.build();
    }

    private static boolean localReadiness(HttpServletRequest request, Environment environment) {
        // The management server shares this filter chain. Check its bound port, not the Host header.
        return "/actuator/health/readiness".equals(request.getRequestURI())
                && "GET".equals(request.getMethod())
                && "127.0.0.1".equals(request.getLocalAddr())
                && "127.0.0.1".equals(request.getRemoteAddr())
                && request.getLocalPort() == environment.getProperty("local.management.port", Integer.class, -1)
                && request.getLocalPort() != environment.getProperty("local.server.port", Integer.class, -1);
    }
}
