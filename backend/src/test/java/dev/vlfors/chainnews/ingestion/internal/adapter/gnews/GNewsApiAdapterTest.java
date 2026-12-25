package dev.vlfors.chainnews.ingestion.internal.adapter.gnews;

import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentityKind;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayloadKind;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GNewsApiAdapterTest {

    private static final Instant FROM = Instant.parse("2026-10-08T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-10-08T12:00:00Z");

    @Test
    void searchesByTopicAndMapsValidArticlesWithoutFetchingPublisherPages() {
        var builder = RestClient.builder().baseUrl("https://gnews.io/api/v4");
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new GNewsApiAdapter(
                builder.build(),
                new ObjectMapper(),
                properties("test-api-key", 2, 10, 0),
                new ArticleIdentityPolicy(),
                Clock.fixed(TO, ZoneOffset.UTC));

        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Api-Key", "test-api-key"))
                .andExpect(queryParam("q", "energy%20markets"))
                .andExpect(queryParam("lang", "en"))
                .andExpect(queryParam("country", "us"))
                .andExpect(queryParam("in", "title,description,content"))
                .andExpect(queryParam("nullable", "image,description"))
                .andExpect(queryParam("sortby", "publishedAt"))
                .andExpect(queryParam("from", FROM.toString()))
                .andExpect(queryParam("to", TO.toString()))
                .andExpect(queryParam("max", "2"))
                .andExpect(queryParam("page", "1"))
                .andRespond(withSuccess(firstPageJson(), MediaType.APPLICATION_JSON));

        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Api-Key", "test-api-key"))
                .andExpect(queryParam("q", "energy%20markets"))
                .andExpect(queryParam("from", FROM.toString()))
                .andExpect(queryParam("to", TO.toString()))
                .andExpect(queryParam("max", "2"))
                .andExpect(queryParam("page", "2"))
                .andRespond(withSuccess(secondPageJson(), MediaType.APPLICATION_JSON));

        var batch = adapter.fetch(request(NewsQuery.us("energy markets")));

        assertThat(adapter.type()).isEqualTo(NewsSourceType.GNEWS_API);
        assertThat(batch.discovered()).isEqualTo(3);
        assertThat(batch.articles()).hasSize(2);
        assertThat(batch.articles().getFirst()).satisfies(fetchedArticle -> {
            var article = fetchedArticle.article();
            assertThat(article.providerExternalId()).isEqualTo("gnews-article-1");
            assertThat(article.originalUrl())
                    .isEqualTo(URI.create("https://publisher.test/news/energy?utm_source=gnews#section"));
            assertThat(article.canonicalUrl()).isEqualTo(URI.create("https://publisher.test/news/energy"));
            assertThat(article.title()).isEqualTo("Energy market update");
            assertThat(article.publisher()).isEqualTo("Reuters");
            assertThat(article.publishedAt().toString()).isEqualTo("2026-10-08T08:30:00Z");
            assertThat(article.content()).contains("Full article content");
            assertThat(article.language()).isEqualTo("en");
            assertThat(fetchedArticle.urlIdentities()).singleElement().satisfies(identity -> {
                assertThat(identity.kind()).isEqualTo(ArticleUrlIdentityKind.PROVIDER_URL);
                assertThat(identity.url()).isEqualTo(article.canonicalUrl());
            });
            assertThat(fetchedArticle.payloads()).singleElement().satisfies(payload -> {
                assertThat(payload.kind()).isEqualTo(SourcePayloadKind.GNEWS_ARTICLE_JSON);
                assertThat(payload.originalUrl()).isEqualTo(article.originalUrl());
                assertThat(payload.finalUrl()).isEqualTo(article.originalUrl());
                assertThat(payload.mediaType()).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
                assertThat(payload.fetchedAt()).isEqualTo(TO);
                var json = new String(payload.body(), StandardCharsets.UTF_8);
                assertThat(json).contains("gnews-article-1", "Full article content");
                assertThat(json).doesNotContain("test-api-key", "X-Api-Key");
            });
        });
        assertThat(batch.failures()).singleElement().satisfies(failure -> {
            assertThat(failure.location()).isEqualTo("https://publisher.test/news/broken");
            assertThat(failure.reason()).contains("content must not be blank");
        });
        server.verify();
    }

    @Test
    void doesNotSendRequestWhenApiKeyIsMissing() {
        var builder = RestClient.builder().baseUrl("https://gnews.io/api/v4");
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new GNewsApiAdapter(
                builder.build(),
                new ObjectMapper(),
                properties("", 10, 20, 0),
                new ArticleIdentityPolicy(),
                Clock.fixed(TO, ZoneOffset.UTC));

        assertThatThrownBy(() -> adapter.fetch(request(NewsQuery.ru("technology"))))
                .isInstanceOf(NewsSourceException.class)
                .hasMessageContaining("CHAINNEWS_GNEWS_API_KEY");
        server.verify();
    }

    @Test
    void exposesQuotaResponseAsSourceFailure() {
        var builder = RestClient.builder().baseUrl("https://gnews.io/api/v4");
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new GNewsApiAdapter(
                builder.build(),
                new ObjectMapper(),
                properties("test-api-key", 10, 20, 0),
                new ArticleIdentityPolicy(),
                Clock.fixed(TO, ZoneOffset.UTC));

        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errors\":[\"Daily quota exceeded\"]}"));

        assertThatThrownBy(() -> adapter.fetch(request(NewsQuery.us("technology"))))
                .isInstanceOf(NewsSourceException.class)
                .hasMessageContaining("HTTP 403")
                .hasMessageContaining("Daily quota exceeded");
        server.verify();
    }

    @Test
    void retriesRateLimitResponses() {
        var builder = RestClient.builder().baseUrl("https://gnews.io/api/v4");
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new GNewsApiAdapter(
                builder.build(),
                new ObjectMapper(),
                properties("test-api-key", 10, 20, 1),
                new ArticleIdentityPolicy(),
                Clock.fixed(TO, ZoneOffset.UTC));

        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errors\":[\"Slow down\"]}"));
        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andRespond(withSuccess(emptyResponseJson(), MediaType.APPLICATION_JSON));

        var batch = adapter.fetch(request(NewsQuery.us("technology")));

        assertThat(batch.discovered()).isZero();
        server.verify();
    }

    @Test
    void returnsLastCompletedSubWindowWhenRequestBudgetIsReached() {
        var midpoint = Instant.parse("2026-10-08T06:00:00Z");
        var builder = RestClient.builder().baseUrl("https://gnews.io/api/v4");
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new GNewsApiAdapter(
                builder.build(),
                new ObjectMapper(),
                properties("test-api-key", 2, 2, 0),
                new ArticleIdentityPolicy(),
                Clock.fixed(TO, ZoneOffset.UTC));

        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andExpect(queryParam("from", FROM.toString()))
                .andExpect(queryParam("to", TO.toString()))
                .andRespond(withSuccess(responseWithTotal(5), MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andExpect(queryParam("from", FROM.toString()))
                .andExpect(queryParam("to", midpoint.toString()))
                .andRespond(withSuccess(emptyResponseJson(), MediaType.APPLICATION_JSON));

        var batch = adapter.fetch(request(NewsQuery.us("technology")));

        assertThat(batch.articles()).isEmpty();
        assertThat(batch.completedThrough()).isEqualTo(midpoint);
        server.verify();
    }

    @Test
    void keepsCheckpointBehindProviderAvailabilityDelay() {
        var availableTo = TO.minus(Duration.ofHours(2));
        var builder = RestClient.builder().baseUrl("https://gnews.io/api/v4");
        var server = MockRestServiceServer.bindTo(builder).build();
        var adapter = new GNewsApiAdapter(
                builder.build(),
                new ObjectMapper(),
                properties("test-api-key", 10, 10, 0, Duration.ofHours(2)),
                new ArticleIdentityPolicy(),
                Clock.fixed(TO, ZoneOffset.UTC));

        server.expect(requestTo(startsWith("https://gnews.io/api/v4/search?")))
                .andExpect(queryParam("from", FROM.toString()))
                .andExpect(queryParam("to", availableTo.toString()))
                .andRespond(withSuccess(emptyResponseJson(), MediaType.APPLICATION_JSON));

        var batch = adapter.fetch(request(NewsQuery.us("technology")));

        assertThat(batch.completedThrough()).isEqualTo(availableTo);
        server.verify();
    }

    private GNewsApiProperties properties(String apiKey, int maxArticles, int maxRequestsPerRun, int maxRetries) {
        return properties(apiKey, maxArticles, maxRequestsPerRun, maxRetries, Duration.ZERO);
    }

    private GNewsApiProperties properties(
            String apiKey, int maxArticles, int maxRequestsPerRun, int maxRetries, Duration availabilityDelay) {
        return new GNewsApiProperties(
                apiKey, maxArticles, maxRequestsPerRun, Duration.ZERO, maxRetries, availabilityDelay);
    }

    private NewsFetchRequest request(NewsQuery query) {
        return new NewsFetchRequest(query, FROM, TO);
    }

    private String firstPageJson() {
        return """
                {
                  "totalArticles": 3,
                  "articles": [
                    {
                      "id": "gnews-article-1",
                      "title": "Energy market update",
                      "description": "Market summary",
                      "content": "Full article content returned by GNews.",
                      "url": "https://publisher.test/news/energy?utm_source=gnews#section",
                      "image": null,
                      "publishedAt": "2026-10-08T08:30:00Z",
                      "lang": "en",
                      "source": {
                        "id": "reuters",
                        "name": "Reuters",
                        "url": "https://reuters.test",
                        "country": "us"
                      }
                    },
                    {
                      "id": "gnews-article-2",
                      "title": "Broken article",
                      "description": null,
                      "content": "",
                      "url": "https://publisher.test/news/broken",
                      "image": null,
                      "publishedAt": "2026-10-08T08:00:00Z",
                      "lang": "en",
                      "source": {
                        "id": "publisher",
                        "name": "Publisher",
                        "url": "https://publisher.test",
                        "country": "us"
                      }
                    }
                  ]
                }
                """;
    }

    private String secondPageJson() {
        return """
                {
                  "totalArticles": 3,
                  "articles": [
                    {
                      "id": "gnews-article-3",
                      "title": "Second page article",
                      "description": "A second page result",
                      "content": "Full second-page content returned by GNews.",
                      "url": "https://publisher.test/news/second-page",
                      "image": null,
                      "publishedAt": "2026-10-08T07:30:00Z",
                      "lang": "en",
                      "source": {
                        "id": "ap",
                        "name": "Associated Press",
                        "url": "https://ap.test",
                        "country": "us"
                      }
                    }
                  ]
                }
                """;
    }

    private String emptyResponseJson() {
        return """
                {
                  "totalArticles": 0,
                  "articles": []
                }
                """;
    }

    private String responseWithTotal(int totalArticles) {
        return """
                {
                  "totalArticles": %d,
                  "articles": []
                }
                """.formatted(totalArticles);
    }
}
