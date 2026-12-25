package dev.vlfors.chainnews.events.internal.application.normalization;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;

/** Deterministic lexical normalization; it does not invent missing semantics. */
public final class EventDescriptionNormalizer {

    public String normalize(String value) {
        Objects.requireNonNull(value, "value must not be null");
        var normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip()
                .replaceAll("\\s+", " ");
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("event description must contain a letter or digit");
        }
        return normalized;
    }
}
