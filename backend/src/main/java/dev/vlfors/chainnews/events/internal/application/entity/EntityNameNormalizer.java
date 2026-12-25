package dev.vlfors.chainnews.events.internal.application.entity;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;

/** Deterministic Unicode normalization used by canonical names and aliases. */
public final class EntityNameNormalizer {

    public static final String VERSION = "entity-name-normalization-v1";

    public String normalize(String value) {
        Objects.requireNonNull(value, "value must not be null");
        var normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip()
                .replaceAll("\\s+", " ");
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("entity name must contain a letter or digit");
        }
        return normalized;
    }
}
