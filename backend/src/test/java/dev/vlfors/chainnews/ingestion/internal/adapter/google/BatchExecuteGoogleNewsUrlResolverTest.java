package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BatchExecuteGoogleNewsUrlResolverTest {

    private static final URI BATCH_EXECUTE_URI = URI.create("https://news.google.com/_/DotsSplashUi/data/batchexecute");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void resolvesPublisherUrlsWithOneBatchRequest() {
        var firstGoogleUrl = googleUrl("first-id");
        var secondGoogleUrl = googleUrl("second-id");
        var firstPublisherUrl = URI.create("https://publisher-one.test/news/first");
        var secondPublisherUrl = URI.create("https://publisher-two.test/news/second");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);

        var redirectedParameterPage = URI.create(parameterPageUrl("first-id") + "&ucbcb=1");
        server.expect(requestTo(parameterPageUrl("first-id")))
                .andExpect(header(HttpHeaders.COOKIE, "SOCS=CAI"))
                .andRespond(withStatus(HttpStatus.FOUND)
                        .location(URI.create(
                                redirectedParameterPage.getRawPath() + "?" + redirectedParameterPage.getRawQuery())));
        server.expect(requestTo(redirectedParameterPage))
                .andRespond(withSuccess(parameterPage("signature-one", "1791450176"), MediaType.TEXT_HTML));
        server.expect(requestTo(parameterPageUrl("second-id")))
                .andRespond(withSuccess(parameterPage("signature-two", "1791450177"), MediaType.TEXT_HTML));
        server.expect(requestTo(BATCH_EXECUTE_URI))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.COOKIE, "SOCS=CAI"))
                .andExpect(content()
                        .string(allOf(
                                containsString("f.req="),
                                containsString("Fbv4je"),
                                containsString("first-id"),
                                containsString("second-id"))))
                .andRespond(
                        withSuccess(batchResponse(firstPublisherUrl, secondPublisherUrl), MediaType.APPLICATION_JSON));

        var resolutions = resolver.resolveAll(List.of(firstGoogleUrl, secondGoogleUrl), "en", "US");

        assertThat(resolutions)
                .containsExactly(
                        GoogleNewsUrlResolution.resolved(firstGoogleUrl, firstPublisherUrl),
                        GoogleNewsUrlResolution.resolved(secondGoogleUrl, secondPublisherUrl));
        server.verify();
    }

    @Test
    void matchesByOrderOnlyWhenEveryUrlHasExactlyOneRowWithoutRequestIds() {
        var first = googleUrl("first-id");
        var second = googleUrl("second-id");
        var firstPublisher = URI.create("https://publisher-one.test/first");
        var secondPublisher = URI.create("https://publisher-two.test/second");

        assertThat(resolveWithoutRequestIds(List.of(first, second), firstPublisher, secondPublisher))
                .containsExactly(
                        GoogleNewsUrlResolution.resolved(first, firstPublisher),
                        GoogleNewsUrlResolution.resolved(second, secondPublisher));
    }

    @Test
    void failsTheWholeBatchInsteadOfShiftingUrlsWhenARowIsMissingWithoutRequestIds() {
        var first = googleUrl("first-id");
        var second = googleUrl("second-id");

        // One row for two URLs: by order it could belong to either, so neither may be resolved.
        var resolutions =
                resolveWithoutRequestIds(List.of(first, second), URI.create("https://publisher-two.test/second"));

        assertThat(resolutions).hasSize(2).allSatisfy(resolution -> {
            assertThat(resolution.isResolved()).isFalse();
            assertThat(resolution.failureReason()).contains("refusing to match by order");
        });
    }

    private List<GoogleNewsUrlResolution> resolveWithoutRequestIds(List<URI> googleUrls, URI... publisherUrls) {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);
        for (var googleUrl : googleUrls) {
            var articleId = googleUrl.getPath().substring(googleUrl.getPath().lastIndexOf('/') + 1);
            server.expect(requestTo(parameterPageUrl(articleId)))
                    .andRespond(
                            withSuccess(parameterPage("signature-" + articleId, "1791450176"), MediaType.TEXT_HTML));
        }
        server.expect(requestTo(BATCH_EXECUTE_URI))
                .andRespond(withSuccess(batchResponseWithoutRequestIds(publisherUrls), MediaType.APPLICATION_JSON));
        var resolutions = resolver.resolveAll(googleUrls, "en", "US");
        server.verify();
        return resolutions;
    }

    private String batchResponseWithoutRequestIds(URI... publisherUrls) {
        var rows = new ArrayList<List<Object>>();
        for (var publisherUrl : publisherUrls) {
            rows.add(Arrays.asList(
                    "wrb.fr",
                    "Fbv4je",
                    objectMapper.writeValueAsString(List.of("garturlres", publisherUrl.toASCIIString(), 1)),
                    null,
                    null,
                    null,
                    "generic"));
        }
        return ")]}'\n\n" + objectMapper.writeValueAsString(rows);
    }

    @Test
    void sendsTheQueryEditionAsRpcLocaleInsteadOfUsEnglish() {
        var googleUrl = googleUrl("ru-id");
        var publisherUrl = URI.create("https://publisher.test/ru");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);
        server.expect(requestTo(URI.create("https://news.google.com/rss/articles/ru-id?hl=ru-RU&gl=RU&ceid=RU:ru")))
                .andRespond(withSuccess(parameterPage("signature", "1791450176"), MediaType.TEXT_HTML));
        server.expect(requestTo(BATCH_EXECUTE_URI))
                .andExpect(content().string(Matchers.anyOf(containsString("RU:ru"), containsString("RU%3Aru"))))
                .andExpect(content()
                        .string(Matchers.not(Matchers.anyOf(containsString("US:en"), containsString("US%3Aen")))))
                .andRespond(withSuccess(batchResponse(publisherUrl), MediaType.APPLICATION_JSON));

        assertThat(resolver.resolveAll(List.of(googleUrl), "ru", "RU"))
                .containsExactly(GoogleNewsUrlResolution.resolved(googleUrl, publisherUrl));
        server.verify();
    }

    @Test
    void keepsParameterFailureIsolatedFromOtherUrls() {
        var validGoogleUrl = googleUrl("valid-id");
        var brokenGoogleUrl = googleUrl("broken-id");
        var publisherUrl = URI.create("https://publisher.test/news/valid");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);

        server.expect(requestTo(parameterPageUrl("valid-id")))
                .andRespond(withSuccess(parameterPage("signature", "1791450176"), MediaType.TEXT_HTML));
        server.expect(requestTo(parameterPageUrl("broken-id")))
                .andRespond(withSuccess("<html><title>Google News</title></html>", MediaType.TEXT_HTML));
        server.expect(requestTo(BATCH_EXECUTE_URI))
                .andExpect(content().string(containsString("valid-id")))
                .andRespond(withSuccess(batchResponse(publisherUrl), MediaType.APPLICATION_JSON));

        var resolutions = resolver.resolveAll(List.of(validGoogleUrl, brokenGoogleUrl), "en", "US");

        assertThat(resolutions.getFirst()).isEqualTo(GoogleNewsUrlResolution.resolved(validGoogleUrl, publisherUrl));
        assertThat(resolutions.get(1)).satisfies(resolution -> {
            assertThat(resolution.googleNewsUrl()).isEqualTo(brokenGoogleUrl);
            assertThat(resolution.isResolved()).isFalse();
            assertThat(resolution.failureReason()).contains("no decoding attributes");
        });
        server.verify();
    }

    @Test
    void rejectsNonGoogleUrlWithoutSendingARequest() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);
        var unexpectedUrl = URI.create("https://publisher.test/news/article");

        var resolutions = resolver.resolveAll(List.of(unexpectedUrl), "en", "US");

        assertThat(resolutions).singleElement().satisfies(resolution -> {
            assertThat(resolution.isResolved()).isFalse();
            assertThat(resolution.failureReason()).contains("https://news.google.com");
        });
        server.verify();
    }

    @Test
    void pacesRequestsAndRetriesThrottledParameterPageHonouringRetryAfter() {
        var googleUrl = googleUrl("throttled-id");
        var publisherUrl = URI.create("https://publisher.test/news/throttled");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);

        server.expect(requestTo(parameterPageUrl("throttled-id")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, "7"));
        server.expect(requestTo(parameterPageUrl("throttled-id")))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(parameterPageUrl("throttled-id")))
                .andRespond(withSuccess(parameterPage("signature", "1791450176"), MediaType.TEXT_HTML));
        server.expect(requestTo(BATCH_EXECUTE_URI))
                .andRespond(withSuccess(batchResponse(publisherUrl), MediaType.APPLICATION_JSON));

        var resolutions = resolver.resolveAll(List.of(googleUrl), "en", "US");

        assertThat(resolutions).containsExactly(GoogleNewsUrlResolution.resolved(googleUrl, publisherUrl));
        assertThat(sleeps).contains(Duration.ofSeconds(7));
        assertThat(sleeps)
                .anySatisfy(delay -> assertThat(delay).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(5)));
        assertThat(sleeps)
                .as("every request after the first waits for the pacing interval")
                .filteredOn(delay -> delay.compareTo(Duration.ofSeconds(1)) <= 0)
                .hasSizeGreaterThanOrEqualTo(3);
        server.verify();
    }

    @Test
    void givesUpAfterMaxAttemptsAndReportsTheLastStatus() {
        var googleUrl = googleUrl("blocked-id");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);
        for (int attempt = 0; attempt < 3; attempt++) {
            server.expect(requestTo(parameterPageUrl("blocked-id")))
                    .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        }

        var resolutions = resolver.resolveAll(List.of(googleUrl), "en", "US");

        assertThat(resolutions).singleElement().satisfies(resolution -> {
            assertThat(resolution.isResolved()).isFalse();
            assertThat(resolution.failureReason()).contains("HTTP 429");
        });
        server.verify();
    }

    @Test
    void doesNotRetryClientErrorsOtherThanThrottling() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var resolver = resolver(builder);
        server.expect(requestTo(parameterPageUrl("missing-id"))).andRespond(withStatus(HttpStatus.NOT_FOUND));

        var resolutions = resolver.resolveAll(List.of(googleUrl("missing-id")), "en", "US");

        assertThat(resolutions.getFirst().failureReason()).contains("HTTP 404");
        server.verify();
    }

    private final List<Duration> sleeps = new ArrayList<>();

    private BatchExecuteGoogleNewsUrlResolver resolver(RestClient.Builder builder) {
        return new BatchExecuteGoogleNewsUrlResolver(
                builder.build(),
                objectMapper,
                new GoogleNewsRssProperties(null, null, null, Duration.ofMillis(500), 3, Duration.ofSeconds(2)),
                sleeps::add);
    }

    private URI googleUrl(String articleId) {
        return URI.create("https://news.google.com/rss/articles/" + articleId + "?oc=5");
    }

    private URI parameterPageUrl(String articleId) {
        return URI.create("https://news.google.com/rss/articles/" + articleId + "?hl=en-US&gl=US&ceid=US:en");
    }

    private String parameterPage(String signature, String timestamp) {
        return """
                <html>
                  <body>
                    <c-wiz>
                      <div data-n-a-sg="%s" data-n-a-ts="%s"></div>
                    </c-wiz>
                  </body>
                </html>
                """.formatted(signature, timestamp);
    }

    private String batchResponse(URI... publisherUrls) {
        var rows = new ArrayList<List<Object>>();
        for (int index = 0; index < publisherUrls.length; index++) {
            var payload =
                    objectMapper.writeValueAsString(List.of("garturlres", publisherUrls[index].toASCIIString(), 1));
            rows.add(Arrays.asList("wrb.fr", "Fbv4je", payload, null, null, null, Integer.toString(index)));
        }
        return ")]}'\n\n" + objectMapper.writeValueAsString(rows);
    }
}
