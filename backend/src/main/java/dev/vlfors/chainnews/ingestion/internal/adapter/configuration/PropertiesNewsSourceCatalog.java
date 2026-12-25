package dev.vlfors.chainnews.ingestion.internal.adapter.configuration;

import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceUnavailableException;
import dev.vlfors.chainnews.ingestion.internal.application.UnknownNewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsIngestionScheduleCatalog;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceCatalog;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsIngestionSchedule;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceDefinition;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.List;

@Component
class PropertiesNewsSourceCatalog implements NewsSourceCatalog, NewsIngestionScheduleCatalog {

    private static final Logger LOG = LoggerFactory.getLogger(PropertiesNewsSourceCatalog.class);

    private final NewsSourcesProperties properties;

    PropertiesNewsSourceCatalog(NewsSourcesProperties properties) {
        this.properties = properties;
        properties
                .sources()
                .forEach((code, settings) -> LOG.info(
                        "Configured news source code={} adapter={} available={} polling={}",
                        code,
                        settings.adapterType(),
                        settings.isAvailable(),
                        settings.polling() != null && settings.polling().isEnabled()));
    }

    @Override
    public NewsSourceDefinition requireAvailable(String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()) {
            throw new IllegalArgumentException("sourceCode must not be blank");
        }

        var normalizedCode = sourceCode.strip();
        var settings = properties.sources().get(normalizedCode);
        if (settings == null) {
            throw new UnknownNewsSourceException(normalizedCode);
        }
        if (!settings.isAvailable()) {
            throw new NewsSourceUnavailableException(normalizedCode);
        }

        return new NewsSourceDefinition(normalizedCode, settings.displayName(), settings.adapterType());
    }

    @Override
    public List<NewsIngestionSchedule> enabledSchedules() {
        return properties.sources().entrySet().stream()
                .filter(entry -> entry.getValue().isAvailable())
                .filter(entry -> entry.getValue().polling() != null)
                .filter(entry -> entry.getValue().polling().isEnabled())
                .map(entry -> toSchedule(entry.getKey(), entry.getValue().polling()))
                .toList();
    }

    private NewsIngestionSchedule toSchedule(String sourceCode, NewsSourcesProperties.PollingProperties polling) {
        var queries = polling.queries().stream()
                .map(query -> new NewsQuery(query, polling.language(), polling.country()))
                .distinct()
                .toList();
        return new NewsIngestionSchedule(sourceCode, polling.cron(), ZoneId.of(polling.zone()), queries);
    }
}
