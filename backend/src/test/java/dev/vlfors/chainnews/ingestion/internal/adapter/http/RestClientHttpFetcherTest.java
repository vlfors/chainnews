package dev.vlfors.chainnews.ingestion.internal.adapter.http;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestClientHttpFetcherTest {

    @Test
    void followsRelativeRedirectAndReturnsFinalUri() {
        var startUri = URI.create("https://news.example.test/articles/encoded");
        var finalUri = URI.create("https://news.example.test/publisher/story");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var fetcher = fetcher(builder);

        server.expect(requestTo(startUri))
                .andRespond(withStatus(HttpStatus.FOUND).location(URI.create("/publisher/story")));
        server.expect(requestTo(finalUri)).andRespond(withSuccess("article body", MediaType.TEXT_HTML));

        var resource = fetcher.get(startUri);

        assertThat(resource.finalUri()).isEqualTo(finalUri);
        assertThat(resource.statusCode()).isEqualTo(200);
        assertThat(new String(resource.body(), StandardCharsets.UTF_8)).isEqualTo("article body");
        server.verify();
    }

    @Test
    void preservesNonSuccessfulResponseForAdapterPolicy() {
        var uri = URI.create("https://publisher.example.test/protected");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var fetcher = fetcher(builder);

        server.expect(requestTo(uri))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).body("blocked"));

        var resource = fetcher.get(uri);

        assertThat(resource.finalUri()).isEqualTo(uri);
        assertThat(resource.statusCode()).isEqualTo(403);
        assertThat(new String(resource.body(), StandardCharsets.UTF_8)).isEqualTo("blocked");
        server.verify();
    }

    @Test
    void rejectsHttpsToHttpRedirect() {
        var secureUri = URI.create("https://publisher.example.test/story");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var fetcher = fetcher(builder);

        server.expect(requestTo(secureUri))
                .andRespond(withStatus(HttpStatus.FOUND).location(URI.create("http://publisher.example.test/story")));

        assertThatThrownBy(() -> fetcher.get(secureUri))
                .isInstanceOf(NewsSourceException.class)
                .hasMessageContaining("HTTPS to HTTP");
        server.verify();
    }

    @Test
    void rejectsResponseLargerThanFiveMegabytes() {
        var uri = URI.create("https://publisher.example.test/oversized");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var fetcher = fetcher(builder);

        server.expect(requestTo(uri)).andRespond(withSuccess("x".repeat(5 * 1024 * 1024 + 1), MediaType.TEXT_HTML));

        assertThatThrownBy(() -> fetcher.get(uri))
                .isInstanceOf(NewsSourceException.class)
                .hasMessageContaining("exceeds");
        server.verify();
    }

    @Test
    void rejectsPrivateAddressBeforeSendingRequest() {
        var builder = RestClient.builder();
        var fetcher = new RestClientHttpFetcher(builder.build(), host -> addresses(host, 10, 0, 0, 8));

        assertThatThrownBy(() -> fetcher.get(URI.create("http://internal.example.test/admin")))
                .isInstanceOf(NewsSourceException.class)
                .hasMessageContaining("non-public address");
    }

    @Test
    void validatesEveryRedirectTargetAgainstSsrfPolicy() {
        var startUri = URI.create("https://publisher.example.test/story");
        var privateUri = URI.create("https://internal.example.test/admin");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var fetcher = new RestClientHttpFetcher(
                builder.build(),
                host -> host.startsWith("internal") ? addresses(host, 192, 168, 1, 10) : publicAddresses(host));

        server.expect(requestTo(startUri))
                .andRespond(withStatus(HttpStatus.FOUND).location(privateUri));

        assertThatThrownBy(() -> fetcher.get(startUri))
                .isInstanceOf(NewsSourceException.class)
                .hasMessageContaining("non-public address");
        server.verify();
    }

    private static RestClientHttpFetcher fetcher(RestClient.Builder builder) {
        return new RestClientHttpFetcher(builder.build(), RestClientHttpFetcherTest::publicAddresses);
    }

    private static InetAddress[] publicAddresses(String host) throws UnknownHostException {
        return addresses(host, 93, 184, 216, 34);
    }

    private static InetAddress[] addresses(String host, int first, int second, int third, int fourth)
            throws UnknownHostException {
        return new InetAddress[] {
            InetAddress.getByAddress(host, new byte[] {(byte) first, (byte) second, (byte) third, (byte) fourth})
        };
    }
}
