package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * @param requestInterval minimum pause between two requests to Google News decoding endpoints
 * @param maxAttempts     attempts per decoding request when Google answers 429/5xx or the network fails
 * @param retryDelay      first retry pause; it doubles per attempt unless Google sends Retry-After
 */
@ConfigurationProperties("chainnews.ingestion.google-news-rss")
record GoogleNewsRssProperties(
        Duration connectTimeout,
        Duration readTimeout,
        Integer maxArticlesPerRun,
        Duration requestInterval,
        Integer maxAttempts,
        Duration retryDelay) {

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(20);
    private static final int DEFAULT_MAX_ARTICLES_PER_RUN = 100;
    private static final Duration DEFAULT_REQUEST_INTERVAL = Duration.ofMillis(500);
    private static final int DEFAULT_MAX_ATTEMPTS = 3;
    private static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(2);

    GoogleNewsRssProperties {
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
        maxArticlesPerRun = maxArticlesPerRun == null ? DEFAULT_MAX_ARTICLES_PER_RUN : maxArticlesPerRun;
        requestInterval = requestInterval == null ? DEFAULT_REQUEST_INTERVAL : requestInterval;
        maxAttempts = maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
        retryDelay = retryDelay == null ? DEFAULT_RETRY_DELAY : retryDelay;

        requirePositiveTimeout(connectTimeout, "connect-timeout");
        requirePositiveTimeout(readTimeout, "read-timeout");
        if (maxArticlesPerRun < 1 || maxArticlesPerRun > 500) {
            throw new IllegalArgumentException("Google News RSS max-articles-per-run must be between 1 and 500");
        }
        if (requestInterval.isNegative() || requestInterval.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Google News RSS request-interval must be between 0 and 30 seconds");
        }
        if (maxAttempts < 1 || maxAttempts > 10) {
            throw new IllegalArgumentException("Google News RSS max-attempts must be between 1 and 10");
        }
        if (retryDelay.isNegative() || retryDelay.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("Google News RSS retry-delay must be between 0 and 1 minute");
        }
    }

    private static void requirePositiveTimeout(Duration timeout, String property) {
        if (timeout.compareTo(Duration.ofMillis(1)) < 0 || timeout.compareTo(Duration.ofMinutes(2)) > 0) {
            throw new IllegalArgumentException("Google News RSS " + property + " must be between 1 ms and 2 minutes");
        }
    }
}
