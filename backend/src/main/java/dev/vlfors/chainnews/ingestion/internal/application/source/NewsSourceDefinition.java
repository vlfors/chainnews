package dev.vlfors.chainnews.ingestion.internal.application.source;

import java.util.Objects;

/**
 * Application-level configuration of one source instance.
 */
public record NewsSourceDefinition(String code, String displayName, NewsSourceType adapterType) {

    public NewsSourceDefinition {
        code = requireText(code, "code");
        displayName = requireText(displayName, "displayName");
        adapterType = Objects.requireNonNull(adapterType, "adapterType must not be null");
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }
}
