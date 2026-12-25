package dev.vlfors.chainnews.ingestion.internal.adapter.gnews;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("chainnews.ingestion.gnews")
record GNewsApiProperties(
        String apiKey,
        Integer maxArticles,
        Integer maxRequestsPerRun,
        Duration requestInterval,
        Integer maxRetries,
        Duration availabilityDelay) {

    private static final int DEFAULT_MAX_ARTICLES = 10;
    private static final int DEFAULT_MAX_REQUESTS_PER_RUN = 20;
    private static final Duration DEFAULT_REQUEST_INTERVAL = Duration.ofSeconds(2);
    private static final int DEFAULT_MAX_RETRIES = 3;
    private static final Duration DEFAULT_AVAILABILITY_DELAY = Duration.ofHours(12);

    GNewsApiProperties {
        apiKey = apiKey == null ? "" : apiKey.strip();
        maxArticles = maxArticles == null ? DEFAULT_MAX_ARTICLES : maxArticles;
        maxRequestsPerRun = maxRequestsPerRun == null ? DEFAULT_MAX_REQUESTS_PER_RUN : maxRequestsPerRun;
        requestInterval = requestInterval == null ? DEFAULT_REQUEST_INTERVAL : requestInterval;
        maxRetries = maxRetries == null ? DEFAULT_MAX_RETRIES : maxRetries;
        availabilityDelay = availabilityDelay == null ? DEFAULT_AVAILABILITY_DELAY : availabilityDelay;
        if (maxArticles < 1 || maxArticles > 100) {
            throw new IllegalArgumentException("GNews max-articles must be between 1 and 100");
        }
        if (maxRequestsPerRun < 1 || maxRequestsPerRun > 1000) {
            throw new IllegalArgumentException("GNews max-requests-per-run must be between 1 and 1000");
        }
        if (requestInterval.isNegative() || requestInterval.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("GNews request-interval must be between 0 and 1 minute");
        }
        if (maxRetries < 0 || maxRetries > 10) {
            throw new IllegalArgumentException("GNews max-retries must be between 0 and 10");
        }
        if (availabilityDelay.isNegative() || availabilityDelay.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("GNews availability-delay must be between 0 and 30 days");
        }
    }

    String requireApiKey() {
        if (apiKey.isBlank()) {
            throw new NewsSourceException("GNews API key is not configured; set CHAINNEWS_GNEWS_API_KEY");
        }
        return apiKey;
    }

    @Override
    public String toString() {
        return "GNewsApiProperties[apiKey=<redacted>, maxArticles="
                + maxArticles + ", maxRequestsPerRun=" + maxRequestsPerRun
                + ", requestInterval=" + requestInterval
                + ", maxRetries=" + maxRetries
                + ", availabilityDelay=" + availabilityDelay + "]";
    }
}
