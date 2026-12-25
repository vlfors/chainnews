package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import dev.vlfors.chainnews.ingestion.internal.adapter.http.FetchedResource;
import dev.vlfors.chainnews.ingestion.internal.adapter.http.HttpFetcher;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentityKind;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GoogleNewsRssAdapterTest {

    @Test
    void mapsValidEntriesAndKeepsPerArticleFailures() {
        var query = NewsQuery.us("energy markets");
        var urlBuilder = new GoogleNewsUrlBuilder();
        var feedUri = urlBuilder.build(query);
        var validGoogleUrl = URI.create("https://news.google.com/rss/articles/valid?oc=5");
        var brokenGoogleUrl = URI.create("https://news.google.com/rss/articles/broken?oc=5");
        var publisherUrl = URI.create("https://publisher.test/markets/story#top");

        var http = new StubHttpFetcher().respond(feedUri, 200, feedUri, rss(validGoogleUrl, brokenGoogleUrl));
        var resolver = new StubGoogleNewsUrlResolver()
                .resolve(validGoogleUrl, publisherUrl)
                .fail(brokenGoogleUrl, "missing decoding attributes");

        var batch = new GoogleNewsRssAdapter(urlBuilder, resolver, http, properties(100), new ArticleIdentityPolicy())
                .fetch(new NewsFetchRequest(
                        query, Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-03T00:00:00Z")));

        assertThat(batch.discovered()).isEqualTo(2);
        assertThat(batch.articles()).singleElement().satisfies(fetchedArticle -> {
            var article = fetchedArticle.article();
            assertThat(article.title()).isEqualTo("Energy market update");
            assertThat(article.originalUrl()).isEqualTo(validGoogleUrl);
            assertThat(article.canonicalUrl()).isEqualTo(URI.create("https://publisher.test/markets/story"));
            assertThat(article.publisher()).isEqualTo("Reuters");
            assertThat(article.content()).isEqualTo("Energy market update");
            assertThat(article.language()).isEqualTo("en");
            assertThat(article.providerExternalId()).isEqualTo(validGoogleUrl.toString());
            assertThat(fetchedArticle.payloads()).isEmpty();
            assertThat(fetchedArticle.urlIdentities()).singleElement().satisfies(identity -> {
                assertThat(identity.kind()).isEqualTo(ArticleUrlIdentityKind.PROVIDER_URL);
                assertThat(identity.url()).isEqualTo(article.canonicalUrl());
            });
        });
        assertThat(batch.failures())
                .singleElement()
                .satisfies(failure -> assertThat(failure)
                        .returns(brokenGoogleUrl.toString(), value -> value.location())
                        .returns("URL_RESOLUTION_FAILED: missing decoding attributes", value -> value.reason())
                        .returns(NewsFetchFailureType.URL_RESOLUTION_FAILED, value -> value.type())
                        .returns(true, value -> value.isRetryable())
                        .returns(Instant.parse("2026-10-02T11:00:00Z"), value -> value.publishedAt()));
        assertThat(batch.completedThrough()).isEqualTo(Instant.parse("2026-10-03T00:00:00Z"));
    }

    @Test
    void filtersOldEntriesBeforeResolvingUrls() {
        var query = NewsQuery.us("energy markets");
        var urlBuilder = new GoogleNewsUrlBuilder();
        var feedUri = urlBuilder.build(query);
        var currentGoogleUrl = URI.create("https://news.google.com/rss/articles/current?oc=5");
        var oldGoogleUrl = URI.create("https://news.google.com/rss/articles/old?oc=5");
        var publisherUrl = URI.create("https://publisher.test/current");
        var http = new StubHttpFetcher()
                .respond(
                        feedUri,
                        200,
                        feedUri,
                        rss(
                                currentGoogleUrl,
                                "Thu, 02 Oct 2026 12:00:00 GMT",
                                oldGoogleUrl,
                                "Thu, 02 Oct 2026 09:00:00 GMT"));
        var resolver = new StubGoogleNewsUrlResolver().resolve(currentGoogleUrl, publisherUrl);

        var batch = new GoogleNewsRssAdapter(urlBuilder, resolver, http, properties(100), new ArticleIdentityPolicy())
                .fetch(new NewsFetchRequest(
                        query, Instant.parse("2026-10-02T10:00:00Z"), Instant.parse("2026-10-02T13:00:00Z")));

        assertThat(batch.articles())
                .singleElement()
                .satisfies(fetchedArticle ->
                        assertThat(fetchedArticle.article().originalUrl()).isEqualTo(currentGoogleUrl));
        assertThat(batch.failures()).isEmpty();
    }

    @Test
    void oversizedWindowProcessesTheOldestArticlesAndReportsPartialProgress() {
        var query = NewsQuery.us("energy markets");
        var urlBuilder = new GoogleNewsUrlBuilder();
        var feedUri = urlBuilder.build(query);
        var newerUrl = URI.create("https://news.google.com/rss/articles/newer?oc=5");
        var olderUrl = URI.create("https://news.google.com/rss/articles/older?oc=5");
        var http = new StubHttpFetcher()
                .respond(
                        feedUri,
                        200,
                        feedUri,
                        rss(newerUrl, "Thu, 02 Oct 2026 12:00:00 GMT", olderUrl, "Thu, 02 Oct 2026 11:00:00 GMT"));
        // Only the older article may be resolved: resolving the newer one would fail the test.
        var resolver = new StubGoogleNewsUrlResolver().resolve(olderUrl, URI.create("https://publisher.test/older"));

        var batch = new GoogleNewsRssAdapter(urlBuilder, resolver, http, properties(1), new ArticleIdentityPolicy())
                .fetch(new NewsFetchRequest(
                        query, Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-03T00:00:00Z")));

        assertThat(batch.articles())
                .singleElement()
                .satisfies(
                        article -> assertThat(article.article().originalUrl()).isEqualTo(olderUrl));
        assertThat(batch.failures()).isEmpty();
        assertThat(batch.completedThrough())
                .as("checkpoint stops at the last processed article, so the newer one is fetched next run")
                .isEqualTo(Instant.parse("2026-10-02T11:00:00Z"));
    }

    private static GoogleNewsRssProperties properties(int maxArticlesPerRun) {
        return new GoogleNewsRssProperties(null, null, maxArticlesPerRun, null, null, null);
    }

    private static String rss(URI validUrl, URI brokenUrl) {
        return rss(validUrl, "Thu, 02 Oct 2026 12:00:00 GMT", brokenUrl, "Thu, 02 Oct 2026 11:00:00 GMT");
    }

    private static String rss(URI firstUrl, String firstPublishedAt, URI secondUrl, String secondPublishedAt) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>Google News</title>
                    <link>https://news.google.test/</link>
                    <description>Test feed</description>
                    <item>
                      <title>Energy market update</title>
                      <link>%s</link>
                      <pubDate>%s</pubDate>
                      <source url="https://reuters.test">Reuters</source>
                    </item>
                    <item>
                      <title>Broken page</title>
                      <link>%s</link>
                      <pubDate>%s</pubDate>
                      <source url="https://broken.test">Broken Publisher</source>
                    </item>
                  </channel>
                </rss>
                """.formatted(firstUrl, firstPublishedAt, secondUrl, secondPublishedAt);
    }

    private static final class StubHttpFetcher implements HttpFetcher {

        private final Map<URI, FetchedResource> responses = new HashMap<>();

        StubHttpFetcher respond(URI request, int status, URI finalUri, String body) {
            responses.put(
                    request,
                    new FetchedResource(
                            finalUri,
                            status,
                            body.stripLeading().startsWith("<?xml") ? "application/rss+xml" : "text/html;charset=UTF-8",
                            body.getBytes(StandardCharsets.UTF_8),
                            Instant.parse("2026-10-02T12:30:00Z")));
            return this;
        }

        @Override
        public FetchedResource get(URI uri) {
            var response = responses.get(uri);
            if (response == null) {
                throw new AssertionError("Unexpected URL: " + uri);
            }
            return response;
        }
    }

    private static final class StubGoogleNewsUrlResolver implements GoogleNewsUrlResolver {

        private final Map<URI, GoogleNewsUrlResolution> resolutions = new HashMap<>();

        StubGoogleNewsUrlResolver resolve(URI googleNewsUrl, URI publisherUrl) {
            resolutions.put(googleNewsUrl, GoogleNewsUrlResolution.resolved(googleNewsUrl, publisherUrl));
            return this;
        }

        StubGoogleNewsUrlResolver fail(URI googleNewsUrl, String reason) {
            resolutions.put(googleNewsUrl, GoogleNewsUrlResolution.failed(googleNewsUrl, reason));
            return this;
        }

        @Override
        public List<GoogleNewsUrlResolution> resolveAll(List<URI> googleNewsUrls, String language, String country) {
            var result = new ArrayList<GoogleNewsUrlResolution>(googleNewsUrls.size());
            for (var googleNewsUrl : googleNewsUrls) {
                var resolution = resolutions.get(googleNewsUrl);
                if (resolution == null) {
                    throw new AssertionError("Unexpected Google News URL: " + googleNewsUrl);
                }
                result.add(resolution);
            }
            return result;
        }
    }
}
