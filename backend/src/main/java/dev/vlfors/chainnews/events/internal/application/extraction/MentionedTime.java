package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Verified source expression and normalized interpretation of event time.
 */
public record MentionedTime(
        String expression,
        EventTimeKind kind,
        TimeGranularity granularity,
        String start,
        String end,
        EvidenceReference evidence) {

    public MentionedTime {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(granularity, "granularity must not be null");
        if (kind == EventTimeKind.UNKNOWN) {
            requireUnknown(expression, start, end, evidence, granularity);
        } else {
            if (expression == null || expression.isBlank()) {
                throw new IllegalArgumentException("expression must not be blank for known time");
            }
            Objects.requireNonNull(evidence, "evidence must not be null for known time");
            if (!evidence.text().contains(expression)) {
                throw new IllegalArgumentException("expression must occur verbatim in evidence");
            }
        }
    }

    public static MentionedTime unknown() {
        return new MentionedTime(null, EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, null, null, null);
    }

    private static void requireUnknown(
            String expression, String start, String end, EvidenceReference evidence, TimeGranularity granularity) {
        if (granularity != TimeGranularity.UNKNOWN) {
            throw new IllegalArgumentException("granularity must be UNKNOWN for UNKNOWN time");
        }
        if (expression != null || start != null || end != null || evidence != null) {
            throw new IllegalArgumentException("UNKNOWN time must not contain source or normalized values");
        }
    }
}
