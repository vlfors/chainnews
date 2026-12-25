package dev.vlfors.chainnews.ingestion.internal.adapter.publisher;

import dev.vlfors.chainnews.ingestion.internal.adapter.http.FetchedResource;
import dev.vlfors.chainnews.ingestion.internal.adapter.http.HttpFetcher;
import dev.vlfors.chainnews.ingestion.internal.adapter.http.UnsafeNewsUrlException;
import dev.vlfors.chainnews.ingestion.internal.application.ArticleContentEnrichmentException;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleContentEnricher;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentity;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleUrlIdentityKind;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayload;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayloadKind;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Enriches provider articles with publisher HTML, extracted text, final URLs, and
 * a verified same-host canonical URL when one is declared by the publisher.
 */
@Component
class HttpPublisherContentEnricher implements ArticleContentEnricher {

    private static final Logger LOG = LoggerFactory.getLogger(HttpPublisherContentEnricher.class);

    private final HttpFetcher httpFetcher;
    private final ArticleIdentityPolicy identityPolicy;
    private final PublisherContentProperties properties;

    HttpPublisherContentEnricher(
            HttpFetcher httpFetcher, ArticleIdentityPolicy identityPolicy, PublisherContentProperties properties) {
        this.httpFetcher = httpFetcher;
        this.identityPolicy = identityPolicy;
        this.properties = properties;
    }

    @Override
    public FetchedArticle enrich(String sourceCode, FetchedArticle fetchedArticle) {
        if (!properties.enabledFor(sourceCode)) {
            LOG.debug("Publisher content enrichment disabled source={}", sourceCode);
            return fetchedArticle;
        }
        if (fetchedArticle.payloads().stream()
                .anyMatch(payload -> payload.kind() == SourcePayloadKind.PUBLISHER_HTML)) {
            return fetchedArticle;
        }

        var article = fetchedArticle.article();
        var requestedUrl = article.canonicalUrl();
        var page = fetch(requestedUrl);
        var document = parseHtml(page);
        var finalUrl = identityPolicy.normalizeUrl(page.finalUri());
        var verifiedCanonicalUrl = verifiedPublisherCanonicalUrl(document, finalUrl);
        var primaryUrl = verifiedCanonicalUrl.orElse(finalUrl);
        var content = extractContent(document);
        var language = extractLanguage(document, article.language());

        var enrichedArticle = new NewsArticle(
                article.providerExternalId(),
                article.originalUrl(),
                primaryUrl,
                article.title(),
                article.publisher(),
                article.publishedAt(),
                content,
                language);
        var payloads = new ArrayList<>(fetchedArticle.payloads());
        payloads.add(new SourcePayload(
                SourcePayloadKind.PUBLISHER_HTML,
                requestedUrl,
                page.finalUri(),
                page.mediaType(),
                page.body(),
                page.fetchedAt()));
        var urlIdentities = new ArrayList<>(fetchedArticle.urlIdentities());
        replaceUrlIdentity(urlIdentities, new ArticleUrlIdentity(ArticleUrlIdentityKind.FINAL_URL, finalUrl));
        verifiedCanonicalUrl.ifPresent(canonical -> replaceUrlIdentity(
                urlIdentities, new ArticleUrlIdentity(ArticleUrlIdentityKind.VERIFIED_CANONICAL, canonical)));
        LOG.debug(
                "Publisher article enriched requestedUrl={} finalUrl={} canonicalUrl={} bytes={}",
                requestedUrl,
                page.finalUri(),
                verifiedCanonicalUrl.map(URI::toASCIIString).orElse("none"),
                page.body().length);
        return new FetchedArticle(enrichedArticle, payloads, urlIdentities);
    }

    private FetchedResource fetch(URI uri) {
        final FetchedResource page;
        try {
            page = httpFetcher.get(uri);
        } catch (UnsafeNewsUrlException exception) {
            throw new ArticleContentEnrichmentException(
                    NewsFetchFailureType.PUBLISHER_REJECTED, exception.getMessage(), exception);
        } catch (NewsSourceException exception) {
            throw new ArticleContentEnrichmentException(
                    NewsFetchFailureType.PUBLISHER_REQUEST_FAILED, exception.getMessage(), exception);
        }

        if (page.isSuccessful()) {
            return page;
        }
        int statusCode = page.statusCode();
        var type = statusCode == 429
                ? NewsFetchFailureType.PUBLISHER_RATE_LIMITED
                : statusCode == 408 || statusCode == 425 || statusCode >= 500
                        ? NewsFetchFailureType.PUBLISHER_UNAVAILABLE
                        : NewsFetchFailureType.PUBLISHER_REJECTED;
        throw new ArticleContentEnrichmentException(type, "Publisher returned HTTP " + statusCode);
    }

    private Document parseHtml(FetchedResource page) {
        try {
            return Jsoup.parse(
                    new ByteArrayInputStream(page.body()), null, page.finalUri().toASCIIString());
        } catch (IOException exception) {
            throw new ArticleContentEnrichmentException(
                    NewsFetchFailureType.INVALID_PUBLISHER_CONTENT, "Publisher HTML could not be parsed", exception);
        }
    }

    private Optional<URI> verifiedPublisherCanonicalUrl(Document document, URI normalizedFinalUri) {
        var canonicalElement = document.selectFirst("link[rel~=(?i)canonical][href]");
        if (canonicalElement == null) {
            return Optional.empty();
        }

        var href = canonicalElement.absUrl("href");
        if (href.isBlank()) {
            return Optional.empty();
        }
        try {
            var canonicalUri = identityPolicy.normalizeUrl(URI.create(href));
            if (samePublisherHost(normalizedFinalUri, canonicalUri)) {
                return Optional.of(canonicalUri);
            }
            LOG.debug(
                    "Ignoring cross-host publisher canonical URL finalUrl={} canonicalUrl={}",
                    normalizedFinalUri,
                    canonicalUri);
        } catch (IllegalArgumentException exception) {
            LOG.debug("Ignoring invalid publisher canonical URL finalUrl={} href={}", normalizedFinalUri, href);
        }
        return Optional.empty();
    }

    private void replaceUrlIdentity(ArrayList<ArticleUrlIdentity> identities, ArticleUrlIdentity replacement) {
        identities.removeIf(identity -> identity.kind() == replacement.kind());
        identities.add(replacement);
    }

    private boolean samePublisherHost(URI first, URI second) {
        return withoutWww(first.getHost()).equalsIgnoreCase(withoutWww(second.getHost()));
    }

    private String withoutWww(String host) {
        return host.replaceFirst("(?i)^www\\.", "");
    }

    /** Below this length an article element is a teaser, alert or author card rather than the story. */
    static final int MIN_ARTICLE_TEXT = 200;

    /**
     * The story text: a marked article body, else the longest {@code <article>} (the first one is often an alert
     * or teaser card), else {@code <main>} or the body when no article element holds a real story.
     */
    private String extractContent(Document document) {
        document.select("script,style,noscript,nav,header,footer,aside,form").remove();
        Element contentRoot = longest(document.select("[itemprop=articleBody]"));
        if (textLength(contentRoot) < MIN_ARTICLE_TEXT) {
            contentRoot = longest(document.select("article"));
        }
        if (textLength(contentRoot) < MIN_ARTICLE_TEXT) {
            for (var wider : Arrays.asList(document.selectFirst("main"), document.body())) {
                if (textLength(wider) > textLength(contentRoot)) contentRoot = wider;
                if (textLength(contentRoot) >= MIN_ARTICLE_TEXT) break;
            }
        }
        if (contentRoot == null || contentRoot.text().isBlank()) {
            throw new ArticleContentEnrichmentException(
                    NewsFetchFailureType.INVALID_PUBLISHER_CONTENT, "Publisher page has no article content");
        }
        return contentRoot.text().strip();
    }

    private static Element longest(List<Element> elements) {
        return elements.stream()
                .max(Comparator.comparingInt(HttpPublisherContentEnricher::textLength))
                .orElse(null);
    }

    private static int textLength(Element element) {
        return element == null ? 0 : element.text().strip().length();
    }

    private String extractLanguage(Document document, String fallbackLanguage) {
        var html = document.selectFirst("html[lang]");
        if (html == null || html.attr("lang").isBlank()) {
            return fallbackLanguage;
        }
        var languageTag = html.attr("lang").strip().toLowerCase(Locale.ROOT);
        int separator = languageTag.indexOf('-');
        return separator > 0 ? languageTag.substring(0, separator) : languageTag;
    }
}
