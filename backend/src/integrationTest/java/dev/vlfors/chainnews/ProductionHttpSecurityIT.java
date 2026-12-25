package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "chainnews.test.external-stack=false",
            "server.address=127.0.0.1",
            "management.server.address=127.0.0.1",
            "management.server.port=0",
            "CHAINNEWS_FORWARD_HEADERS_STRATEGY=NATIVE",
            "CHAINNEWS_TRUSTED_PROXIES=127.0.0.1/32",
            "chainnews.query.enabled=true",
            "chainnews.query.cursor-secret=synthetic-32-byte-key-for-query-security-test",
            "chainnews.validation.llm-revocation-admin.enabled=true",
            "chainnews.validation.shadow-promotion-admin.enabled=true"
        })
@ActiveProfiles({"test", "prod"})
@Import(TestcontainersConfiguration.class)
class ProductionHttpSecurityIT {
    @LocalServerPort
    int appPort;

    @LocalManagementPort
    int managementPort;

    @Autowired
    JdbcClient jdbc;

    @Test
    void separatesReadinessAndTracksClientsBehindTheTrustedProxy() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            assertThat(get(client, managementPort, "/actuator/health/readiness", "127.0.0.1"))
                    .isEqualTo(200);
            assertThat(get(client, appPort, "/actuator/health/readiness", "127.0.0.1"))
                    .isEqualTo(403);
            assertThat(get(client, appPort, "/api/v1/relations/11111111-2222-3333-4444-555555555555", "192.0.2.1"))
                    .isEqualTo(403);
            assertThat(get(client, appPort, "/api/v1/events", "192.0.2.1")).isEqualTo(200);
            assertThat(get(client, appPort, "/api/v1/events", "192.0.2.2")).isEqualTo(200);
            assertThat(jdbc.sql("SELECT count(*) FROM public_query_rate_buckets")
                            .query(Integer.class)
                            .single())
                    .isEqualTo(2);
        }
    }

    private static int get(HttpClient client, int port, String path, String address)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Forwarded-For", address)
                .build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
