package dev.vlfors.chainnews.events.internal.application.extraction;

/**
 * Source expression and normalized interpretation of an event time.
 * Normalized values use an ISO-8601 representation appropriate to the stated
 * granularity.
 */
public record MentionedTimeDraft(
        String expression,
        EventTimeKind kind,
        TimeGranularity granularity,
        String start,
        String end,
        String segmentId) {

    public static MentionedTimeDraft unknown() {
        return new MentionedTimeDraft(null, EventTimeKind.UNKNOWN, TimeGranularity.UNKNOWN, null, null, null);
    }
}
