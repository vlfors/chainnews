package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.FetchNews;
import dev.vlfors.chainnews.ingestion.internal.application.FetchNewsResult;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP adapter that starts a manual ingestion run for a configured news source.
 */
@RestController
@RequestMapping("/api/v1/ingestion")
@Profile("!prod & !production")
@ConditionalOnProperty(prefix = "chainnews.ingestion", name = "manual-http-enabled", havingValue = "true")
class NewsIngestionController {

    private final FetchNews fetchNews;

    NewsIngestionController(FetchNews fetchNews) {
        this.fetchNews = fetchNews;
    }

    @PostMapping("/{sourceCode}")
    FetchNewsResult fetchNews(
            @PathVariable String sourceCode,
            @RequestParam String query,
            @RequestParam(defaultValue = "en") String language,
            @RequestParam(defaultValue = "US") String country) {
        return fetchNews.execute(sourceCode, new NewsQuery(query, language, country));
    }
}
