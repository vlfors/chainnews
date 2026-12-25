package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.FeedException;
import com.rometools.rome.io.SyndFeedInput;
import dev.vlfors.chainnews.ingestion.internal.adapter.http.FetchedResource;
import dev.vlfors.chainnews.ingestion.internal.adapter.http.HttpFetcher;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchBatch;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailureType;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSource;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reads Google News RSS feeds, filters entries by the requested time window, and
 * resolves aggregator links to publisher URLs before producing normalized articles.
 */
@Component
class GoogleNewsRssAdapter implements NewsSource {

    private static final Logger LOG = LoggerFactory.getLogger(GoogleNewsRssAdapter.class);
    private static final String UNKNOWN_SOURCE = "UNKNOWN_SOURCE";

    private final GoogleNewsUrlBuilder urlBuilder;
    private final GoogleNewsUrlResolver urlResolver;
    private final HttpFetcher httpFetcher;
    private final GoogleNewsRssProperties properties;
    private final ArticleIdentityPolicy identityPolicy;

    GoogleNewsRssAdapter(
            GoogleNewsUrlBuilder urlBuilder,
            GoogleNewsUrlResolver urlResolver,
            HttpFetcher httpFetcher,
            GoogleNewsRssProperties properties,
            ArticleIdentityPolicy identityPolicy) {
        this.urlBuilder = urlBuilder;
        this.urlResolver = urlResolver;
        this.httpFetcher = httpFetcher;
        this.properties = properties;
        this.identityPolicy = identityPolicy;
    }

    @Override
    public NewsSourceType type() {
        return NewsSourceType.GOOGLE_NEWS_RSS;
    }

    @Override
    public NewsFetchBatch fetch(NewsFetchRequest request) {
        var query = request.query();
        var feedUri = urlBuilder.build(query);
        var feedResource = httpFetcher.get(feedUri);
        if (!feedResource.isSuccessful()) {
            throw new NewsSourceException("Google News RSS returned HTTP " + feedResource.statusCode());
        }

        var feed = parseFeed(feedResource);
        var articles = new ArrayList<FetchedArticle>();
        var failures = new ArrayList<NewsFetchFailure>();
        var candidates = new ArrayList<ArticleCandidate>();
        int skippedOutsideWindow = 0;

        for (var entry : feed.getEntries()) {
            try {
                var candidate = toCandidate(entry);
                if (isInsideRequestedWindow(candidate, request)) {
                    candidates.add(candidate);
                } else {
                    skippedOutsideWindow++;
                }
            } catch (RuntimeException exception) {
                failures.add(NewsFetchFailure.permanent(
                        failureLocation(entry),
                        NewsFetchFailureType.INVALID_FEED_ENTRY,
                        failureReason(exception),
                        entry.getPublishedDate() == null
                                ? null
                                : entry.getPublishedDate().toInstant()));
            }
        }

        LOG.info(
                "Google News RSS feed parsed entries={} inWindow={} skippedOutsideWindow={} invalidEntries={}",
                feed.getEntries().size(),
                candidates.size(),
                skippedOutsideWindow,
                failures.size());

        var completedThrough = request.toInclusive();
        if (candidates.size() > properties.maxArticlesPerRun()) {
            // Process the oldest N and report partial progress: the next run starts from this checkpoint (minus
            // the overlap) instead of failing on the same oversized window forever.
            candidates.sort(Comparator.comparing(ArticleCandidate::publishedAt)
                    .thenComparing(candidate -> candidate.originalUrl().toString()));
            var deferred = candidates.size() - properties.maxArticlesPerRun();
            candidates = new ArrayList<>(candidates.subList(0, properties.maxArticlesPerRun()));
            completedThrough = candidates.getLast().publishedAt();
            LOG.warn(
                    "Google News RSS window has too many articles; processing oldest max={} deferred={} "
                            + "window=[{}, {}] completedThrough={}",
                    properties.maxArticlesPerRun(),
                    deferred,
                    request.fromInclusive(),
                    request.toInclusive(),
                    completedThrough);
        }

        var resolutions = urlResolver.resolveAll(
                candidates.stream().map(ArticleCandidate::originalUrl).toList(), query.language(), query.country());
        if (resolutions.size() != candidates.size()) {
            throw new IllegalStateException("Google News URL resolver returned an unexpected result count");
        }
        logResolutionSummary(resolutions);

        for (int index = 0; index < candidates.size(); index++) {
            var candidate = candidates.get(index);
            var resolution = resolutions.get(index);
            if (!candidate.originalUrl().equals(resolution.googleNewsUrl())) {
                throw new IllegalStateException("Google News URL resolver changed result order");
            }
            if (!resolution.isResolved()) {
                failures.add(NewsFetchFailure.retryable(
                        candidate.originalUrl().toASCIIString(),
                        NewsFetchFailureType.URL_RESOLUTION_FAILED,
                        "URL_RESOLUTION_FAILED: " + resolution.failureReason(),
                        candidate.publishedAt()));
                continue;
            }

            try {
                articles.add(mapArticle(candidate, resolution.publisherUrl(), query.language()));
            } catch (RuntimeException exception) {
                var location = candidate.originalUrl().toASCIIString();
                var reason = failureReason(exception);
                LOG.debug(
                        "Google News article mapping failed publisherUrl={} reason={}",
                        resolution.publisherUrl(),
                        reason);
                failures.add(NewsFetchFailure.permanent(
                        location, NewsFetchFailureType.MAPPING_FAILED, reason, candidate.publishedAt()));
            }
        }

        LOG.info("Google News RSS fetch finished articles={} failures={}", articles.size(), failures.size());
        return new NewsFetchBatch(articles, failures, completedThrough);
    }

    private void logResolutionSummary(List<GoogleNewsUrlResolution> resolutions) {
        if (resolutions.isEmpty()) {
            return;
        }
        long failed = resolutions.stream()
                .filter(resolution -> !resolution.isResolved())
                .count();
        if (failed * 2 > resolutions.size()) {
            LOG.warn(
                    "Google News URL decoder degraded resolved={} failed={}; Google may have changed its internal API",
                    resolutions.size() - failed,
                    failed);
        } else {
            LOG.info("Google News URLs resolved resolved={} failed={}", resolutions.size() - failed, failed);
        }
    }

    private String failureLocation(SyndEntry entry) {
        if (entry.getLink() != null && !entry.getLink().isBlank()) {
            return entry.getLink().strip();
        }
        if (entry.getUri() != null && !entry.getUri().isBlank()) {
            return entry.getUri().strip();
        }
        return "google-news-rss:unknown-entry";
    }

    private String failureReason(RuntimeException exception) {
        if (exception.getMessage() == null || exception.getMessage().isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return exception.getClass().getSimpleName() + ": " + exception.getMessage();
    }

    private SyndFeed parseFeed(FetchedResource resource) {
        try (var reader = new InputStreamReader(new ByteArrayInputStream(resource.body()), StandardCharsets.UTF_8)) {
            return new SyndFeedInput().build(reader);
        } catch (IOException | FeedException exception) {
            throw new NewsSourceException("Google News RSS could not be parsed", exception);
        }
    }

    private ArticleCandidate toCandidate(SyndEntry entry) {
        if (entry.getLink() == null || entry.getLink().isBlank()) {
            throw new IllegalArgumentException("RSS entry has no link");
        }
        if (entry.getPublishedDate() == null) {
            throw new IllegalArgumentException("RSS entry has no publication date");
        }

        var originalUrl = URI.create(entry.getLink());
        return new ArticleCandidate(entry, originalUrl, entry.getPublishedDate().toInstant());
    }

    private boolean isInsideRequestedWindow(ArticleCandidate candidate, NewsFetchRequest request) {
        return !candidate.publishedAt().isBefore(request.fromInclusive())
                && !candidate.publishedAt().isAfter(request.toInclusive());
    }

    private FetchedArticle mapArticle(ArticleCandidate candidate, URI publisherUrl, String fallbackLanguage) {
        var entry = candidate.entry();
        var canonicalUrl = identityPolicy.normalizeUrl(publisherUrl);

        var article = new NewsArticle(
                providerExternalId(entry),
                candidate.originalUrl(),
                canonicalUrl,
                entry.getTitle(),
                extractSource(entry, canonicalUrl),
                candidate.publishedAt(),
                entry.getTitle(),
                fallbackLanguage);
        return FetchedArticle.withoutPayload(article);
    }

    private String providerExternalId(SyndEntry entry) {
        if (entry.getUri() != null && !entry.getUri().isBlank()) {
            return entry.getUri().strip();
        }
        return entry.getLink().strip();
    }

    private String extractSource(SyndEntry entry, URI canonicalUrl) {
        if (entry.getSource() != null
                && entry.getSource().getTitle() != null
                && !entry.getSource().getTitle().isBlank()) {
            return entry.getSource().getTitle().strip();
        }

        return entry.getForeignMarkup().stream()
                .filter(element -> "source".equalsIgnoreCase(element.getName()))
                .map(element -> element.getText())
                .filter(source -> !source.isBlank())
                .map(String::strip)
                .findFirst()
                .orElseGet(() -> canonicalUrl.getHost() == null
                        ? UNKNOWN_SOURCE
                        : canonicalUrl.getHost().replaceFirst("^www\\.", ""));
    }

    private record ArticleCandidate(SyndEntry entry, URI originalUrl, Instant publishedAt) {}
}
