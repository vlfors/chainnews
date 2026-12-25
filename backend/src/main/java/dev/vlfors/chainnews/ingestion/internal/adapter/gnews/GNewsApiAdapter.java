package dev.vlfors.chainnews.ingestion.internal.adapter.gnews;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchBatch;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsFetchFailure;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSource;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayload;
import dev.vlfors.chainnews.ingestion.internal.application.port.SourcePayloadKind;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import dev.vlfors.chainnews.ingestion.internal.domain.ArticleIdentityPolicy;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsFetchRequest;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.springframework.beans.factory.annotation.Qualifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Retrieves incremental news batches from GNews with paging, throttling, retries,
 * bounded request budgets, and preservation of the provider's raw JSON payload.
 */
@Component
class GNewsApiAdapter implements NewsSource {

    private static final Logger LOG = LoggerFactory.getLogger(GNewsApiAdapter.class);
    private static final String API_KEY_HEADER = "X-Api-Key";
    private static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_QUERY_LENGTH = 200;
    private static final long MAX_PROVIDER_RESULTS = 1000;
    private static final int MAX_WINDOW_SPLIT_DEPTH = 20;
    private static final Duration MINIMUM_SPLITTABLE_WINDOW = Duration.ofSeconds(2);
    private static final Duration MAX_RETRY_DELAY = Duration.ofSeconds(30);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final GNewsApiProperties properties;
    private final ArticleIdentityPolicy identityPolicy;
    private final Clock clock;
    private final Object requestPacingMonitor = new Object();
    private long nextRequestNanos;

    GNewsApiAdapter(
            @Qualifier("gNewsRestClient") RestClient restClient,
            ObjectMapper objectMapper,
            GNewsApiProperties properties,
            ArticleIdentityPolicy identityPolicy,
            Clock clock) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.identityPolicy = identityPolicy;
        this.clock = clock;
    }

    @Override
    public NewsSourceType type() {
        return NewsSourceType.GNEWS_API;
    }

    @Override
    public NewsFetchBatch fetch(NewsFetchRequest request) {
        var query = request.query();
        if (query.query().length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException("GNews query must not exceed " + MAX_QUERY_LENGTH + " characters");
        }
        properties.requireApiKey();

        var availableTo = request.toInclusive().minus(properties.availabilityDelay());
        if (!request.fromInclusive().isBefore(availableTo)) {
            LOG.info(
                    "GNews window is not available yet from={} availableTo={} availabilityDelay={}",
                    request.fromInclusive(),
                    availableTo,
                    properties.availabilityDelay());
            return new NewsFetchBatch(List.of(), List.of(), request.fromInclusive());
        }
        var availableRequest = new NewsFetchRequest(query, request.fromInclusive(), availableTo);

        var articles = new LinkedHashMap<String, FetchedArticle>();
        var failures = new ArrayList<NewsFetchFailure>();
        var budget = new RequestBudget(properties.maxRequestsPerRun());
        var progress = new FetchProgress(availableRequest.fromInclusive());
        LOG.info(
                "GNews fetch started window=[{}, {}] requestBudget={} pageSize={}",
                availableRequest.fromInclusive(),
                availableRequest.toInclusive(),
                properties.maxRequestsPerRun(),
                properties.maxArticles());

        try {
            fetchWindow(availableRequest, budget, articles, failures, progress, 0);
        } catch (RequestBudgetExhaustedException exception) {
            if (progress.completedThrough().equals(availableRequest.fromInclusive())) {
                LOG.warn(
                        "GNews request budget exhausted before any window was completed requestBudget={}",
                        properties.maxRequestsPerRun());
                throw exception;
            }
            LOG.info("GNews request budget reached; completed interval through {}", progress.completedThrough());
        }

        LOG.info(
                "GNews fetch finished articles={} failures={} requestsUsed={}/{} completedThrough={}",
                articles.size(),
                failures.size(),
                budget.used(),
                properties.maxRequestsPerRun(),
                progress.completedThrough());
        return new NewsFetchBatch(List.copyOf(articles.values()), failures, progress.completedThrough());
    }

    private void fetchWindow(
            NewsFetchRequest request,
            RequestBudget budget,
            Map<String, FetchedArticle> articles,
            ArrayList<NewsFetchFailure> failures,
            FetchProgress progress,
            int splitDepth) {
        var firstPage = request(request, 1, budget);
        if (firstPage.totalArticles() > MAX_PROVIDER_RESULTS) {
            splitAndFetch(request, budget, articles, failures, progress, splitDepth);
            return;
        }

        var pageCount = pageCount(firstPage.totalArticles());
        if (pageCount - 1 > budget.remaining() && canSplit(request, splitDepth)) {
            splitAndFetch(request, budget, articles, failures, progress, splitDepth);
            return;
        }

        collect(firstPage, request.query(), articles, failures);
        for (int page = 2; page <= pageCount; page++) {
            var response = request(request, page, budget);
            if (response.articles().isEmpty()) {
                break;
            }
            collect(response, request.query(), articles, failures);
        }
        progress.complete(request.toInclusive());
    }

    private void splitAndFetch(
            NewsFetchRequest request,
            RequestBudget budget,
            Map<String, FetchedArticle> articles,
            ArrayList<NewsFetchFailure> failures,
            FetchProgress progress,
            int splitDepth) {
        var duration = Duration.between(request.fromInclusive(), request.toInclusive());
        if (splitDepth >= MAX_WINDOW_SPLIT_DEPTH || duration.compareTo(MINIMUM_SPLITTABLE_WINDOW) < 0) {
            throw new NewsSourceException("GNews result window still exceeds 1000 articles after splitting");
        }

        var midpoint = request.fromInclusive().plusMillis(duration.toMillis() / 2);
        LOG.debug(
                "GNews window split depth={} window=[{}, {}] midpoint={} remainingBudget={}",
                splitDepth + 1,
                request.fromInclusive(),
                request.toInclusive(),
                midpoint,
                budget.remaining());
        fetchWindow(
                new NewsFetchRequest(request.query(), request.fromInclusive(), midpoint),
                budget,
                articles,
                failures,
                progress,
                splitDepth + 1);
        fetchWindow(
                new NewsFetchRequest(request.query(), midpoint, request.toInclusive()),
                budget,
                articles,
                failures,
                progress,
                splitDepth + 1);
    }

    private boolean canSplit(NewsFetchRequest request, int splitDepth) {
        return splitDepth < MAX_WINDOW_SPLIT_DEPTH
                && Duration.between(request.fromInclusive(), request.toInclusive())
                                .compareTo(MINIMUM_SPLITTABLE_WINDOW)
                        >= 0;
    }

    private int pageCount(long totalArticles) {
        var availableArticles = Math.max(0, Math.min(totalArticles, MAX_PROVIDER_RESULTS));
        return Math.max(1, (int) ((availableArticles + properties.maxArticles() - 1) / properties.maxArticles()));
    }

    private void collect(
            GNewsApiResponse response,
            NewsQuery query,
            Map<String, FetchedArticle> articles,
            ArrayList<NewsFetchFailure> failures) {
        for (var article : response.articles()) {
            try {
                var mapped = toFetchedArticle(article, query.language());
                articles.putIfAbsent(mapped.article().providerExternalId(), mapped);
            } catch (RuntimeException exception) {
                LOG.debug(
                        "GNews article mapping failed location={} reason={}",
                        failureLocation(article),
                        failureReason(exception));
                failures.add(new NewsFetchFailure(failureLocation(article), failureReason(exception)));
            }
        }
    }

    private GNewsApiResponse request(NewsFetchRequest fetchRequest, int page, RequestBudget budget) {
        var apiKey = properties.requireApiKey();
        for (int attempt = 0; ; attempt++) {
            budget.acquire();
            awaitRequestPermit();
            try {
                var response = executeRequest(fetchRequest, page, apiKey);
                LOG.debug(
                        "GNews request window=[{}, {}] page={} totalArticles={} returned={}",
                        fetchRequest.fromInclusive(),
                        fetchRequest.toInclusive(),
                        page,
                        response.totalArticles(),
                        response.articles().size());
                return response;
            } catch (GNewsHttpException exception) {
                if (!exception.retryable()) {
                    LOG.warn("GNews request rejected: {}", exception.getMessage());
                    throw exception;
                }
                if (attempt >= properties.maxRetries()) {
                    LOG.warn("GNews request failed after {} retries: {}", attempt, exception.getMessage());
                    throw exception;
                }
                waitBeforeRetry(attempt, exception.getMessage());
            } catch (RestClientException exception) {
                if (attempt >= properties.maxRetries()) {
                    throw new NewsSourceException("GNews API request failed", exception);
                }
                waitBeforeRetry(attempt, exception.getClass().getSimpleName());
            }
        }
    }

    private GNewsApiResponse executeRequest(NewsFetchRequest fetchRequest, int page, String apiKey) {
        var query = fetchRequest.query();
        return restClient
                .get()
                .uri(uriBuilder -> uriBuilder
                        .path("/search")
                        .queryParam("q", query.query())
                        .queryParam("lang", query.language())
                        .queryParam("country", query.country().toLowerCase(Locale.ROOT))
                        .queryParam("in", "title,description,content")
                        .queryParam("nullable", "image,description")
                        .queryParam("sortby", "publishedAt")
                        .queryParam("from", fetchRequest.fromInclusive().toString())
                        .queryParam("to", fetchRequest.toInclusive().toString())
                        .queryParam("max", properties.maxArticles())
                        .queryParam("page", page)
                        .build())
                .header(API_KEY_HEADER, apiKey)
                .exchangeForRequiredValue((request, response) -> {
                    var body = readBody(response.getBody());
                    var statusCode = response.getStatusCode().value();
                    if (statusCode < 200 || statusCode >= 300) {
                        throw apiFailure(statusCode, body);
                    }
                    try {
                        return objectMapper.readValue(body, GNewsApiResponse.class);
                    } catch (RuntimeException exception) {
                        throw new NewsSourceException("GNews API returned invalid JSON", exception);
                    }
                });
    }

    private void awaitRequestPermit() {
        var intervalNanos = properties.requestInterval().toNanos();
        if (intervalNanos == 0) {
            return;
        }

        synchronized (requestPacingMonitor) {
            var remainingNanos = nextRequestNanos - System.nanoTime();
            if (remainingNanos > 0) {
                sleep(Duration.ofNanos(remainingNanos));
            }
            nextRequestNanos = System.nanoTime() + intervalNanos;
        }
    }

    private void waitBeforeRetry(int attempt, String reason) {
        var multiplier = 1L << Math.min(attempt, 20);
        var delay = Duration.ofSeconds(multiplier);
        if (delay.compareTo(MAX_RETRY_DELAY) > 0) {
            delay = MAX_RETRY_DELAY;
        }
        LOG.warn("Retrying GNews request after {} because {}", delay, reason);
        sleep(delay);
    }

    private void sleep(Duration duration) {
        try {
            TimeUnit.NANOSECONDS.sleep(duration.toNanos());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new NewsSourceException("Interrupted while waiting to call GNews", exception);
        }
    }

    private FetchedArticle toFetchedArticle(GNewsApiArticle article, String fallbackLanguage) {
        if (article == null) {
            throw new IllegalArgumentException("GNews response contains a null article");
        }

        var originalUrl = URI.create(requireText(article.url(), "url"));
        var canonicalUrl = identityPolicy.normalizeUrl(originalUrl);
        var publisher = article.source() == null ? null : article.source().name();
        var language = article.lang() == null || article.lang().isBlank() ? fallbackLanguage : article.lang();

        var normalizedArticle = new NewsArticle(
                requireText(article.id(), "id"),
                originalUrl,
                canonicalUrl,
                requireText(article.title(), "title"),
                requireText(publisher, "source.name"),
                Instant.parse(requireText(article.publishedAt(), "publishedAt")),
                requireText(article.content(), "content"),
                language);
        var payload = new SourcePayload(
                SourcePayloadKind.GNEWS_ARTICLE_JSON,
                originalUrl,
                originalUrl,
                "application/json",
                objectMapper.writeValueAsBytes(article),
                clock.instant());
        return new FetchedArticle(normalizedArticle, List.of(payload));
    }

    private GNewsHttpException apiFailure(int statusCode, byte[] body) {
        var details =
                new String(body, StandardCharsets.UTF_8).replaceAll("\\s+", " ").strip();
        if (details.length() > 500) {
            details = details.substring(0, 500) + "...";
        }
        var message = "GNews API returned HTTP " + statusCode;
        if (!details.isBlank()) {
            message += ": " + details;
        }
        return new GNewsHttpException(message, statusCode);
    }

    private byte[] readBody(InputStream inputStream) throws IOException {
        var body = inputStream.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (body.length > MAX_RESPONSE_BYTES) {
            throw new NewsSourceException("GNews API response exceeds " + MAX_RESPONSE_BYTES + " bytes");
        }
        return body;
    }

    private String failureLocation(GNewsApiArticle article) {
        if (article == null) {
            return "gnews:unknown-article";
        }
        if (article.url() != null && !article.url().isBlank()) {
            return article.url().strip();
        }
        if (article.id() != null && !article.id().isBlank()) {
            return "gnews:" + article.id().strip();
        }
        return "gnews:unknown-article";
    }

    private String failureReason(RuntimeException exception) {
        if (exception.getMessage() == null || exception.getMessage().isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return exception.getClass().getSimpleName() + ": " + exception.getMessage();
    }

    private String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("GNews article " + field + " must not be blank");
        }
        return value.strip();
    }

    private static final class RequestBudget {

        private final int maximumRequests;
        private int remaining;

        private RequestBudget(int maximumRequests) {
            this.maximumRequests = maximumRequests;
            this.remaining = maximumRequests;
        }

        private int used() {
            return maximumRequests - remaining;
        }

        private void acquire() {
            if (remaining == 0) {
                throw new RequestBudgetExhaustedException(
                        "GNews request budget exhausted before the window was completed");
            }
            remaining--;
        }

        private int remaining() {
            return remaining;
        }
    }

    private static final class RequestBudgetExhaustedException extends NewsSourceException {

        private RequestBudgetExhaustedException(String message) {
            super(message);
        }
    }

    private static final class FetchProgress {

        private Instant completedThrough;

        private FetchProgress(Instant completedThrough) {
            this.completedThrough = completedThrough;
        }

        private Instant completedThrough() {
            return completedThrough;
        }

        private void complete(Instant checkpoint) {
            if (checkpoint.isAfter(completedThrough)) {
                completedThrough = checkpoint;
            }
        }
    }

    private static final class GNewsHttpException extends NewsSourceException {

        private final int statusCode;

        private GNewsHttpException(String message, int statusCode) {
            super(message);
            this.statusCode = statusCode;
        }

        private boolean retryable() {
            return statusCode == 429 || statusCode >= 500;
        }
    }
}
