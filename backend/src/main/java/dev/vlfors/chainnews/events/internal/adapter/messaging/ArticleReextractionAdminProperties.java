package dev.vlfors.chainnews.events.internal.adapter.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/**
 * Admin re-extraction of stored articles. Disabled by default. The per-article cost is an
 * estimate of one extraction call at the current model and prompt; the budget of a request is
 * divided by it.
 */
@ConfigurationProperties("chainnews.events.extraction.reextraction-admin")
public record ArticleReextractionAdminProperties(
        Boolean enabled, BigDecimal estimatedCostPerArticleUsd, Integer maxArticlesPerRequest) {
    public ArticleReextractionAdminProperties {
        enabled = enabled != null && enabled;
        estimatedCostPerArticleUsd =
                estimatedCostPerArticleUsd == null ? new BigDecimal("0.005") : estimatedCostPerArticleUsd;
        maxArticlesPerRequest = maxArticlesPerRequest == null ? 1_000 : maxArticlesPerRequest;
        if (estimatedCostPerArticleUsd.signum() <= 0) {
            throw new IllegalArgumentException("estimated-cost-per-article-usd must be positive");
        }
        if (maxArticlesPerRequest < 1 || maxArticlesPerRequest > 10_000) {
            throw new IllegalArgumentException("max-articles-per-request must be within [1, 10000]");
        }
    }
}
