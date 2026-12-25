package dev.vlfors.chainnews.ingestion.internal.adapter.configuration;

import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

@ConfigurationProperties("chainnews.ingestion")
public record NewsSourcesProperties(Map<String, SourceProperties> sources) {

    public NewsSourcesProperties {
        sources = sources == null ? Map.of() : Map.copyOf(sources);
    }

    public record SourceProperties(
            String displayName, NewsSourceType adapterType, Boolean available, PollingProperties polling) {

        boolean isAvailable() {
            return Boolean.TRUE.equals(available);
        }
    }

    public record PollingProperties(
            Boolean enabled, String cron, String zone, List<String> queries, String language, String country) {

        public PollingProperties {
            queries = queries == null ? List.of() : List.copyOf(queries);
        }

        boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }
    }
}
