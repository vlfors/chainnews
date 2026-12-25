package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Component
class BatchExecuteGoogleNewsUrlResolver implements GoogleNewsUrlResolver {

    private static final Logger LOG = LoggerFactory.getLogger(BatchExecuteGoogleNewsUrlResolver.class);
    private static final String GOOGLE_NEWS_HOST = "news.google.com";
    private static final String GOOGLE_CONSENT_COOKIE = "SOCS=CAI";
    private static final URI BATCH_EXECUTE_URI = URI.create("https://news.google.com/_/DotsSplashUi/data/batchexecute");
    private static final String RPC_ID = "Fbv4je";
    private static final int MAX_PARAMETER_REDIRECTS = 3;
    private static final int MAX_GOOGLE_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final Pattern SIGNATURE_PATTERN = Pattern.compile("data-n-a-sg=\"([^\"]+)\"");
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile("data-n-a-ts=\"([^\"]+)\"");

    private static final Duration MAX_RETRY_DELAY = Duration.ofSeconds(30);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final GoogleNewsRssProperties properties;
    private final Sleeper sleeper;
    private long nextRequestNanos = System.nanoTime();

    @Autowired
    BatchExecuteGoogleNewsUrlResolver(
            @Qualifier("googleNewsRestClient") RestClient restClient,
            ObjectMapper objectMapper,
            GoogleNewsRssProperties properties) {
        this(restClient, objectMapper, properties, duration -> TimeUnit.NANOSECONDS.sleep(duration.toNanos()));
    }

    BatchExecuteGoogleNewsUrlResolver(
            RestClient restClient, ObjectMapper objectMapper, GoogleNewsRssProperties properties, Sleeper sleeper) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.sleeper = sleeper;
    }

    /** Waiting is injected so tests observe pauses without spending wall-clock time. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    @Override
    public List<GoogleNewsUrlResolution> resolveAll(List<URI> googleNewsUrls, String language, String country) {
        var urls = List.copyOf(googleNewsUrls);
        var results = new ArrayList<GoogleNewsUrlResolution>(urls.size());
        for (int index = 0; index < urls.size(); index++) {
            results.add(null);
        }

        var pending = new ArrayList<PendingResolution>();
        var parameterFailures = new TreeMap<String, Integer>();
        for (int index = 0; index < urls.size(); index++) {
            var googleNewsUrl = urls.get(index);
            try {
                var articleId = extractArticleId(googleNewsUrl);
                var parameters = fetchDecodingParameters(articleId, language, country);
                pending.add(new PendingResolution(
                        index, googleNewsUrl, articleId, parameters.timestamp(), parameters.signature()));
            } catch (RuntimeException exception) {
                var reason = failureReason(exception);
                parameterFailures.merge(reason, 1, Integer::sum);
                results.set(index, GoogleNewsUrlResolution.failed(googleNewsUrl, reason));
            }
        }

        if (!parameterFailures.isEmpty()) {
            LOG.warn(
                    "Google News decoding parameters unavailable failed={} total={} reasons={}",
                    urls.size() - pending.size(),
                    urls.size(),
                    parameterFailures);
        }
        if (!pending.isEmpty()) {
            resolvePending(pending, results, "%s:%s".formatted(country, language));
        }
        return List.copyOf(results);
    }

    /** @param rpcLocale the feed edition, {@code COUNTRY:language} as in the {@code ceid} parameter */
    private void resolvePending(
            List<PendingResolution> pending, List<GoogleNewsUrlResolution> results, String rpcLocale) {
        try {
            var decoded = decode(pending, rpcLocale);
            if (decoded.byRequestId().isEmpty()) {
                // Order is trustworthy only when every pending URL got exactly one row; a missing row would
                // shift every later publisher URL onto the wrong article.
                if (decoded.inResponseOrder().size() != pending.size()) {
                    throw new NewsSourceException("Google News batch response has no request ids and "
                            + decoded.inResponseOrder().size() + " of " + pending.size()
                            + " publisher URLs; refusing to match by order");
                }
                LOG.warn(
                        "Google News batch response has no request ids; matching by response order pending={} decoded={}",
                        pending.size(),
                        decoded.inResponseOrder().size());
            }
            for (int offset = 0; offset < pending.size(); offset++) {
                var item = pending.get(offset);
                var publisherUrl = decoded.byRequestId().get(item.index());
                if (publisherUrl == null
                        && decoded.byRequestId().isEmpty()
                        && offset < decoded.inResponseOrder().size()) {
                    publisherUrl = decoded.inResponseOrder().get(offset);
                }

                if (publisherUrl == null) {
                    results.set(
                            item.index(),
                            GoogleNewsUrlResolution.failed(
                                    item.googleNewsUrl(), "Google News batch response has no publisher URL"));
                } else {
                    results.set(item.index(), GoogleNewsUrlResolution.resolved(item.googleNewsUrl(), publisherUrl));
                }
            }
        } catch (RuntimeException exception) {
            var reason = failureReason(exception);
            LOG.warn("Google News batch decoding failed pending={} reason={}", pending.size(), reason);
            for (var item : pending) {
                results.set(item.index(), GoogleNewsUrlResolution.failed(item.googleNewsUrl(), reason));
            }
        }
    }

    private DecodingParameters fetchDecodingParameters(String articleId, String language, String country) {
        var currentUri = parameterPageUri(articleId, language, country);
        var visitedUris = new HashSet<URI>();

        for (int redirectCount = 0; redirectCount <= MAX_PARAMETER_REDIRECTS; redirectCount++) {
            if (!visitedUris.add(currentUri)) {
                throw new NewsSourceException("Google News parameter page redirect loop");
            }

            var response = exchangeGet(currentUri);
            if (!isRedirect(response.statusCode())) {
                if (!isSuccessful(response.statusCode())) {
                    throw new NewsSourceException("Google News parameter page returned HTTP " + response.statusCode());
                }
                return parseDecodingParameters(response.body());
            }
            if (redirectCount == MAX_PARAMETER_REDIRECTS) {
                throw new NewsSourceException(
                        "Google News parameter page exceeded " + MAX_PARAMETER_REDIRECTS + " redirects");
            }
            if (response.location() == null) {
                throw new NewsSourceException("Google News parameter page redirect has no Location header");
            }

            var nextUri = currentUri.resolve(response.location());
            requireGoogleNewsUri(nextUri);
            currentUri = nextUri;
        }

        throw new IllegalStateException("Parameter redirect loop completed unexpectedly");
    }

    private HttpResponse exchangeGet(URI uri) {
        return withRetries(
                "Google News parameter page request failed",
                () -> restClient
                        .get()
                        .uri(uri)
                        .header(HttpHeaders.COOKIE, GOOGLE_CONSENT_COOKIE)
                        .exchangeForRequiredValue((request, response) -> toHttpResponse(response)));
    }

    private DecodedBatch decode(List<PendingResolution> pending, String rpcLocale) {
        var requestJson = batchRequestJson(pending, rpcLocale);
        var formBody = "f.req=" + URLEncoder.encode(requestJson, StandardCharsets.UTF_8);

        var response = withRetries(
                "Google News batch decoder request failed",
                () -> restClient
                        .post()
                        .uri(BATCH_EXECUTE_URI)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .header(HttpHeaders.ORIGIN, "https://news.google.com")
                        .header(HttpHeaders.REFERER, "https://news.google.com/")
                        .header(HttpHeaders.COOKIE, GOOGLE_CONSENT_COOKIE)
                        .body(formBody)
                        .exchangeForRequiredValue((request, clientResponse) -> toHttpResponse(clientResponse)));
        if (!isSuccessful(response.statusCode())) {
            throw new NewsSourceException("Google News batch decoder returned HTTP " + response.statusCode());
        }
        return parseBatchResponse(response.body());
    }

    private HttpResponse toHttpResponse(ClientHttpResponse response) throws IOException {
        return new HttpResponse(
                response.getStatusCode().value(),
                response.getHeaders().getLocation(),
                response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER),
                readBody(response.getBody()));
    }

    /**
     * Paces every Google request and retries throttling (429), server errors (5xx) and network
     * failures with exponential back-off. The last response is returned when attempts run out,
     * so callers keep reporting the real HTTP status.
     */
    private HttpResponse withRetries(String failureMessage, Supplier<HttpResponse> request) {
        for (int attempt = 1; ; attempt++) {
            awaitRequestPermit();
            HttpResponse response;
            try {
                response = request.get();
            } catch (RestClientException exception) {
                if (attempt >= properties.maxAttempts()) {
                    throw new NewsSourceException(failureMessage, exception);
                }
                backOff(attempt, null, exception.getClass().getSimpleName());
                continue;
            }
            if (!isRetryable(response.statusCode()) || attempt >= properties.maxAttempts()) {
                return response;
            }
            backOff(attempt, response.retryAfter(), "HTTP " + response.statusCode());
        }
    }

    private boolean isRetryable(int statusCode) {
        return statusCode == HttpStatus.TOO_MANY_REQUESTS.value() || statusCode >= 500;
    }

    private synchronized void awaitRequestPermit() {
        var remainingNanos = nextRequestNanos - System.nanoTime();
        if (remainingNanos > 0) {
            sleep(Duration.ofNanos(remainingNanos));
        }
        nextRequestNanos = System.nanoTime() + properties.requestInterval().toNanos();
    }

    private void backOff(int attempt, String retryAfter, String reason) {
        var delay = retryAfterDelay(retryAfter);
        if (delay == null) {
            var exponential = properties.retryDelay().multipliedBy(1L << Math.min(attempt - 1, 10));
            // Up to +25% jitter so parallel runs do not retry in lockstep.
            var jitterBound = exponential.toMillis() / 4;
            delay = exponential.plusMillis(
                    jitterBound > 0 ? ThreadLocalRandom.current().nextLong(jitterBound + 1) : 0);
        }
        if (delay.compareTo(MAX_RETRY_DELAY) > 0) {
            delay = MAX_RETRY_DELAY;
        }
        LOG.warn(
                "Retrying Google News request attempt={} of {} after {} because {}",
                attempt + 1,
                properties.maxAttempts(),
                delay,
                reason);
        sleep(delay);
    }

    /** Retry-After in seconds; the HTTP-date form is ignored and falls back to back-off. */
    private Duration retryAfterDelay(String retryAfter) {
        if (retryAfter == null) {
            return null;
        }
        try {
            var seconds = Long.parseLong(retryAfter.strip());
            return seconds >= 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void sleep(Duration duration) {
        try {
            sleeper.sleep(duration);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new NewsSourceException("Interrupted while waiting to call Google News", exception);
        }
    }

    private String batchRequestJson(List<PendingResolution> pending, String rpcLocale) {
        var envelopes = new ArrayList<List<Object>>(pending.size());
        for (var item : pending) {
            var innerRequest = Arrays.asList(
                    "garturlreq",
                    rpcContext(rpcLocale),
                    item.articleId(),
                    parseTimestamp(item.timestamp()),
                    item.signature());
            envelopes.add(Arrays.asList(
                    RPC_ID, objectMapper.writeValueAsString(innerRequest), null, Integer.toString(item.index())));
        }
        return objectMapper.writeValueAsString(List.of(envelopes));
    }

    private List<Object> rpcContext(String rpcLocale) {
        return Arrays.asList(
                Arrays.asList(
                        "X",
                        "X",
                        Arrays.asList("X", "X"),
                        null,
                        null,
                        1,
                        1,
                        rpcLocale,
                        null,
                        1,
                        null,
                        null,
                        null,
                        null,
                        null,
                        0,
                        1),
                "X",
                "X",
                1,
                Arrays.asList(1, 1, 1),
                1,
                1,
                null,
                0,
                0,
                null,
                0);
    }

    private long parseTimestamp(String timestamp) {
        try {
            return Long.parseLong(timestamp);
        } catch (NumberFormatException exception) {
            throw new NewsSourceException("Google News decoding timestamp is invalid", exception);
        }
    }

    private DecodingParameters parseDecodingParameters(String html) {
        var signatureMatcher = SIGNATURE_PATTERN.matcher(html);
        var timestampMatcher = TIMESTAMP_PATTERN.matcher(html);
        if (!signatureMatcher.find() || !timestampMatcher.find()) {
            throw new NewsSourceException("Google News parameter page has no decoding attributes");
        }
        return new DecodingParameters(signatureMatcher.group(1), timestampMatcher.group(1));
    }

    private DecodedBatch parseBatchResponse(String responseBody) {
        var json = stripBatchPrefix(responseBody);
        var root = objectMapper.readTree(json);
        if (root == null || !root.isArray()) {
            throw new NewsSourceException("Google News batch decoder returned an unexpected response");
        }

        var byRequestId = new HashMap<Integer, URI>();
        var inResponseOrder = new ArrayList<URI>();
        for (var row : root) {
            if (!isDecoderRow(row)) {
                continue;
            }

            var payload = parsePayload(row.get(2));
            if (payload == null
                    || !payload.isArray()
                    || payload.size() < 2
                    || !"garturlres".equals(payload.get(0).asString())) {
                continue;
            }

            var publisherUrl = requirePublisherUri(URI.create(payload.get(1).asString()));
            inResponseOrder.add(publisherUrl);
            requestId(row).ifPresent(requestId -> byRequestId.put(requestId, publisherUrl));
        }

        if (inResponseOrder.isEmpty()) {
            throw new NewsSourceException("Google News batch decoder returned no publisher URLs");
        }
        return new DecodedBatch(Map.copyOf(byRequestId), List.copyOf(inResponseOrder));
    }

    private JsonNode parsePayload(JsonNode payloadNode) {
        if (payloadNode == null || payloadNode.isNull()) {
            return null;
        }
        return payloadNode.isString() ? objectMapper.readTree(payloadNode.asString()) : payloadNode;
    }

    private boolean isDecoderRow(JsonNode row) {
        if (row == null || !row.isArray() || row.size() < 3) {
            return false;
        }
        return "wrb.fr".equals(row.get(0).asString())
                || RPC_ID.equals(row.get(1).asString());
    }

    private Optional<Integer> requestId(JsonNode row) {
        for (int index = row.size() - 1; index >= 3; index--) {
            var cell = row.get(index);
            if (cell == null || cell.isNull() || !cell.isValueNode()) {
                continue;
            }
            try {
                return Optional.of(Integer.parseInt(cell.asString()));
            } catch (NumberFormatException ignored) {
                // Some Google responses contain service metadata instead of a request id.
            }
        }
        return Optional.empty();
    }

    private String stripBatchPrefix(String responseBody) {
        var body = responseBody;
        int separator = body.indexOf("\n\n");
        if (separator >= 0) {
            body = body.substring(separator + 2);
        }
        body = body.stripLeading();
        if (body.startsWith(")]}'")) {
            int lineEnd = body.indexOf('\n');
            body = lineEnd >= 0 ? body.substring(lineEnd + 1) : body.substring(4);
        }
        if (body.isBlank()) {
            throw new NewsSourceException("Google News batch decoder returned an empty response");
        }
        return body.strip();
    }

    private URI parameterPageUri(String articleId, String language, String country) {
        return UriComponentsBuilder.fromUriString("https://news.google.com/rss/articles/{articleId}")
                .queryParam("hl", "%s-%s".formatted(language, country))
                .queryParam("gl", country)
                .queryParam("ceid", "%s:%s".formatted(country, language))
                .buildAndExpand(articleId)
                .encode()
                .toUri();
    }

    private String extractArticleId(URI uri) {
        requireGoogleNewsUri(uri);
        var segments = uri.getPath().split("/");
        if (segments.length < 3) {
            throw new NewsSourceException("Invalid Google News article URL");
        }
        var container = segments[segments.length - 2];
        var articleId = segments[segments.length - 1];
        if (!("articles".equals(container) || "read".equals(container)) || articleId.isBlank()) {
            throw new NewsSourceException("Invalid Google News article URL");
        }
        return articleId;
    }

    private void requireGoogleNewsUri(URI uri) {
        if (uri == null
                || !"https".equalsIgnoreCase(uri.getScheme())
                || !GOOGLE_NEWS_HOST.equalsIgnoreCase(uri.getHost())) {
            throw new NewsSourceException("Google News URL must use https://" + GOOGLE_NEWS_HOST);
        }
    }

    private URI requirePublisherUri(URI uri) {
        if (uri.getHost() == null
                || (!("https".equalsIgnoreCase(uri.getScheme())) && !("http".equalsIgnoreCase(uri.getScheme())))
                || GOOGLE_NEWS_HOST.equalsIgnoreCase(uri.getHost())) {
            throw new NewsSourceException("Google News decoder returned an invalid publisher URL");
        }
        return uri;
    }

    private String readBody(InputStream inputStream) throws IOException {
        var body = inputStream.readNBytes(MAX_GOOGLE_RESPONSE_BYTES + 1);
        if (body.length > MAX_GOOGLE_RESPONSE_BYTES) {
            throw new NewsSourceException("Google News response exceeds " + MAX_GOOGLE_RESPONSE_BYTES + " bytes");
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    private boolean isSuccessful(int statusCode) {
        return statusCode >= 200 && statusCode < 300;
    }

    private boolean isRedirect(int statusCode) {
        return statusCode == HttpStatus.MOVED_PERMANENTLY.value()
                || statusCode == HttpStatus.FOUND.value()
                || statusCode == HttpStatus.SEE_OTHER.value()
                || statusCode == HttpStatus.TEMPORARY_REDIRECT.value()
                || statusCode == HttpStatus.PERMANENT_REDIRECT.value();
    }

    private String failureReason(RuntimeException exception) {
        if (exception.getMessage() == null || exception.getMessage().isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return exception.getMessage();
    }

    private record HttpResponse(int statusCode, URI location, String retryAfter, String body) {}

    private record DecodingParameters(String signature, String timestamp) {}

    private record PendingResolution(
            int index, URI googleNewsUrl, String articleId, String timestamp, String signature) {}

    private record DecodedBatch(Map<Integer, URI> byRequestId, List<URI> inResponseOrder) {}
}
