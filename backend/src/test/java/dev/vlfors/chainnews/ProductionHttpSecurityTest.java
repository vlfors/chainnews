package dev.vlfors.chainnews;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProductionHttpSecurityTest {
    private static final String ID = "11111111-2222-3333-4444-555555555555";
    private static final String READINESS = "/actuator/health/readiness";
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(ProductionHttpSecurityConfiguration.class)
            .withPropertyValues("local.server.port=8080", "local.management.port=8081");

    @ParameterizedTest
    @ValueSource(strings = {"prod", "production", "local,prod"})
    void onlyPublicReadsAndLocalReadinessPass(String profiles) {
        runner.withPropertyValues("spring.profiles.active=" + profiles, "chainnews.query.enabled=true")
                .run(context -> {
                    var filter = context.getBean("springSecurityFilterChain", Filter.class);
                    for (var path : List.of(
                            "/api/v1/events",
                            "/api/v1/chains",
                            "/api/v1/chains/" + ID,
                            "/api/v1/events/" + ID + "/chains")) {
                        check(filter, "GET", path, 204);
                        check(filter, "HEAD", path, 204);
                        check(filter, "OPTIONS", path, 403);
                        check(filter, "POST", path, 403);
                    }
                    for (var path : List.of(
                            "/api/v1/admin/paid-runs",
                            "/api/v1/ingestion/google-news",
                            "/api/v1/articles",
                            "/api/v1/relations/" + ID,
                            "/api/v1/chains/private",
                            "/api/v1/events/" + ID,
                            "/api/v1/events/",
                            "/api/v1/chains/" + ID + "/details",
                            "/actuator",
                            READINESS,
                            "/unknown")) {
                        check(filter, "GET", path, 403);
                        check(filter, "HEAD", path, 403);
                    }
                    check(filter, "GET", READINESS, 8081, "127.0.0.1", 204);
                    check(filter, "GET", READINESS, 8081, "192.0.2.1", 403);
                    check(filter, "GET", "/actuator/metrics", 8081, "127.0.0.1", 403);
                });
    }

    @Test
    void publicReadsAreOffByDefaultAndSharedPortNeverExposesReadiness() {
        runner.withPropertyValues("spring.profiles.active=prod", "local.management.port=8080")
                .run(context -> {
                    var filter = context.getBean("springSecurityFilterChain", Filter.class);
                    check(filter, "GET", "/api/v1/events", 403);
                    check(filter, "GET", READINESS, 403);
                });
    }

    private static void check(Filter filter, String method, String path, int expected) throws Exception {
        check(filter, method, path, 8080, "127.0.0.1", expected);
    }

    private static void check(Filter filter, String method, String path, int port, String peer, int expected)
            throws Exception {
        var request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        request.setLocalPort(port);
        request.setLocalAddr("127.0.0.1");
        request.setRemoteAddr(peer);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(204));
        assertThat(response.getStatus()).as("%s %s on %d", method, path, port).isEqualTo(expected);
    }
}
