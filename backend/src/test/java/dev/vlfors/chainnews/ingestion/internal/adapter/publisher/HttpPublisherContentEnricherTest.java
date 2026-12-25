package dev.vlfors.chainnews.ingestion.internal.adapter.publisher;

import dev.vlfors.chainnews.ingestion.internal.adapter.http.FetchedResource;
import dev.vlfors.chainnews.ingestion.internal.adapter.http.HttpFetcher;
import dev.vlfors.chainnews.ingestion.internal.application.ArticleContentEnrichmentException;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentityKind;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayload;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayloadKind;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpPublisherContentEnricherTest {

    private static final String SOURCE_CODE = "gnews";
    private static final URI REQUESTED_URL = URI.create("https://publisher.test/news/story?utm_source=gnews");
    private static final URI FINAL_URL = URI.create("https://www.publisher.test/news/story?utm_source=redirect");
    private static final Instant FETCHED_AT = Instant.parse("2026-10-09T12:00:00Z");

    @Test
    void addsFullPublisherHtmlAndPreservesProviderPayload() {
        var html = """
                <html lang="en-US">
                  <head>
                    <link rel="canonical" href="/news/canonical?utm_source=publisher#top">
                  </head>
                  <body>
                    <nav>Navigation</nav>
                    <article><h1>Full story</h1><p>The complete publisher text.</p></article>
                  </body>
                </html>
                """;
        var fetcher = new StubHttpFetcher(new FetchedResource(
                FINAL_URL, 200, "text/html;charset=UTF-8", html.getBytes(StandardCharsets.UTF_8), FETCHED_AT));
        var providerPayload = new SourcePayload(
                SourcePayloadKind.GNEWS_ARTICLE_JSON,
                REQUESTED_URL,
                REQUESTED_URL,
                "application/json",
                "{\"content\":\"truncated... [4690 chars]\"}".getBytes(StandardCharsets.UTF_8),
                FETCHED_AT.minusSeconds(5));
        var fetchedArticle = new FetchedArticle(article(), List.of(providerPayload));

        var enriched = new HttpPublisherContentEnricher(fetcher, new ArticleIdentityPolicy(), enabledProperties())
                .enrich(SOURCE_CODE, fetchedArticle);

        assertThat(fetcher.requestedUrl).isEqualTo(REQUESTED_URL);
        assertThat(enriched.article().canonicalUrl())
                .isEqualTo(URI.create("https://www.publisher.test/news/canonical"));
        assertThat(enriched.article().content()).isEqualTo("Full story The complete publisher text.");
        assertThat(enriched.article().language()).isEqualTo("en");
        assertThat(enriched.urlIdentities())
                .extracting(identity -> identity.kind())
                .containsExactly(
                        ArticleUrlIdentityKind.PROVIDER_URL,
                        ArticleUrlIdentityKind.FINAL_URL,
                        ArticleUrlIdentityKind.VERIFIED_CANONICAL);
        assertThat(enriched.urlIdentities().get(1).url())
                .isEqualTo(URI.create("https://www.publisher.test/news/story"));
        assertThat(enriched.urlIdentities().get(2).url())
                .isEqualTo(URI.create("https://www.publisher.test/news/canonical"));
        assertThat(enriched.payloads()).hasSize(2);
        assertThat(enriched.payloads().getFirst()).isEqualTo(providerPayload);
        assertThat(enriched.payloads().getLast()).satisfies(payload -> {
            assertThat(payload.kind()).isEqualTo(SourcePayloadKind.PUBLISHER_HTML);
            assertThat(payload.originalUrl()).isEqualTo(REQUESTED_URL);
            assertThat(payload.finalUrl()).isEqualTo(FINAL_URL);
            assertThat(payload.mediaType()).isEqualTo("text/html;charset=UTF-8");
            assertThat(payload.body()).isEqualTo(html.getBytes(StandardCharsets.UTF_8));
            assertThat(payload.fetchedAt()).isEqualTo(FETCHED_AT);
        });
    }

    /** REL-47: the first {@code <article>} is often an alert or teaser card, not the story. */
    @Test
    void picksTheStoryInsteadOfTheFirstShortArticleCard() {
        var story = "Texas' oil and gas commission will reinstate public comment. ".repeat(6);
        assertThat(content("""
                <html><body>
                  <article>2 flood warnings in effect for Val Verde County</article>
                  <article><h1>Commission</h1><p>%s</p></article>
                </body></html>
                """.formatted(story)))
                .startsWith("Commission Texas'")
                .contains("reinstate public comment");
        assertThat(content("""
                <html><body>
                  <article>Nov 9, 2026 By Dominic Basulto Where Will XRP Be in 2030?</article>
                  <div class="story"><p>%s</p></div>
                </body></html>
                """.formatted(story)))
                .as("no article element holds the story → the body")
                .contains("reinstate public comment");
        assertThat(content("""
                <html><body>
                  <article>Related: short teaser</article>
                  <div itemprop="articleBody"><p>%s</p></div>
                </body></html>
                """.formatted(story))).startsWith("Texas'");
    }

    private String content(String html) {
        var fetcher = new StubHttpFetcher(new FetchedResource(
                FINAL_URL, 200, "text/html;charset=UTF-8", html.getBytes(StandardCharsets.UTF_8), FETCHED_AT));
        return new HttpPublisherContentEnricher(fetcher, new ArticleIdentityPolicy(), enabledProperties())
                .enrich(SOURCE_CODE, FetchedArticle.withoutPayload(article()))
                .article()
                .content();
    }

    @Test
    void classifiesRetryablePublisherResponse() {
        var fetcher = new StubHttpFetcher(new FetchedResource(
                REQUESTED_URL, 503, "text/html", "unavailable".getBytes(StandardCharsets.UTF_8), FETCHED_AT));
        var enricher = new HttpPublisherContentEnricher(fetcher, new ArticleIdentityPolicy(), enabledProperties());

        assertThatThrownBy(() -> enricher.enrich(SOURCE_CODE, FetchedArticle.withoutPayload(article())))
                .isInstanceOfSatisfying(
                        ArticleContentEnrichmentException.class,
                        exception -> assertThat(exception.failureType())
                                .isEqualTo(NewsFetchFailureType.PUBLISHER_UNAVAILABLE))
                .hasMessageContaining("HTTP 503");
    }

    @Test
    void keepsFinalUrlSeparateWhenPublisherDoesNotDeclareCanonicalUrl() {
        var html = "<html><main><p>Publisher text without canonical metadata.</p></main></html>";
        var fetcher = new StubHttpFetcher(
                new FetchedResource(FINAL_URL, 200, "text/html", html.getBytes(StandardCharsets.UTF_8), FETCHED_AT));

        var enriched = new HttpPublisherContentEnricher(fetcher, new ArticleIdentityPolicy(), enabledProperties())
                .enrich(SOURCE_CODE, FetchedArticle.withoutPayload(article()));

        assertThat(enriched.article().canonicalUrl()).isEqualTo(URI.create("https://www.publisher.test/news/story"));
        assertThat(enriched.urlIdentities())
                .extracting(identity -> identity.kind())
                .containsExactly(ArticleUrlIdentityKind.PROVIDER_URL, ArticleUrlIdentityKind.FINAL_URL);
    }

    @Test
    void doesNotFetchPublisherAgainWhenHtmlIsAlreadyPresent() {
        var htmlPayload = new SourcePayload(
                SourcePayloadKind.PUBLISHER_HTML,
                REQUESTED_URL,
                REQUESTED_URL,
                "text/html",
                "<html><body>existing</body></html>".getBytes(StandardCharsets.UTF_8),
                FETCHED_AT);
        var fetchedArticle = new FetchedArticle(article(), List.of(htmlPayload));
        var fetcher = new StubHttpFetcher(null);

        var result = new HttpPublisherContentEnricher(fetcher, new ArticleIdentityPolicy(), enabledProperties())
                .enrich(SOURCE_CODE, fetchedArticle);

        assertThat(result).isSameAs(fetchedArticle);
        assertThat(fetcher.requestedUrl).isNull();
    }

    @Test
    void leavesProviderContentUntouchedWhenPublisherFetchIsDisabledForSource() {
        var fetchedArticle = FetchedArticle.withoutPayload(article());
        var fetcher = new StubHttpFetcher(null);
        var properties = new PublisherContentProperties(true, Map.of(SOURCE_CODE, false));

        var result = new HttpPublisherContentEnricher(fetcher, new ArticleIdentityPolicy(), properties)
                .enrich(SOURCE_CODE, fetchedArticle);

        assertThat(result).isSameAs(fetchedArticle);
        assertThat(result.article().content()).isEqualTo("Truncated provider content.");
        assertThat(fetcher.requestedUrl).isNull();
    }

    private PublisherContentProperties enabledProperties() {
        return new PublisherContentProperties(true, Map.of());
    }

    private NewsArticle article() {
        return new NewsArticle(
                "provider-id",
                REQUESTED_URL,
                REQUESTED_URL,
                "Story title",
                "Publisher",
                Instant.parse("2026-10-09T10:00:00Z"),
                "Truncated provider content.",
                "en");
    }

    private static final class StubHttpFetcher implements HttpFetcher {

        private final FetchedResource response;
        private URI requestedUrl;

        private StubHttpFetcher(FetchedResource response) {
            this.response = response;
        }

        @Override
        public FetchedResource get(URI uri) {
            requestedUrl = uri;
            if (response == null) {
                throw new AssertionError("Publisher page must not be requested");
            }
            return response;
        }
    }
}
