package dev.vlfors.chainnews.events.internal.application.classification;

import java.util.Locale;
import java.util.regex.Pattern;

/** Canonical lexical form used by deterministic event-label policies. */
public final class EventLabelNormalizer {

    private static final Pattern LABEL_SEPARATOR = Pattern.compile("[^A-Z0-9]+");
    private static final Pattern EDGE_SEPARATOR = Pattern.compile("^_+|_+$");

    private EventLabelNormalizer() {}

    public static String normalize(String value) {
        if (value == null) return null;
        var separated =
                LABEL_SEPARATOR.matcher(value.strip().toUpperCase(Locale.ROOT)).replaceAll("_");
        var normalized = EDGE_SEPARATOR.matcher(separated).replaceAll("");
        return normalized.isEmpty() ? null : normalized;
    }
}
