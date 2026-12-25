package dev.vlfors.chainnews.ingestion.internal.domain;

import java.util.Locale;

public record NewsQuery(String query, String language, String country) {

    public NewsQuery {
        query = requireText(query, "query");
        language = requireText(language, "language").toLowerCase(Locale.ROOT);
        country = requireText(country, "country").toUpperCase(Locale.ROOT);
    }

    public static NewsQuery us(String query) {
        return new NewsQuery(query, "en", "US");
    }

    public static NewsQuery ru(String query) {
        return new NewsQuery(query, "ru", "RU");
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }
}
