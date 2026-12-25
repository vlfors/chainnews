package dev.vlfors.chainnews.ingestion.internal.application.source;

import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;

import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

public record NewsIngestionSchedule(String sourceCode, String cron, ZoneId zone, List<NewsQuery> queries) {

    public NewsIngestionSchedule {
        sourceCode = requireText(sourceCode, "sourceCode");
        cron = requireText(cron, "cron");
        zone = Objects.requireNonNull(zone, "zone must not be null");
        queries = List.copyOf(Objects.requireNonNull(queries, "queries must not be null"));
        if (queries.isEmpty()) {
            throw new IllegalArgumentException("queries must not be empty");
        }
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }
}
