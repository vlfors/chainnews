package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Applies the event-mention progression policy without changing or discarding
 * the extracted mention.
 */
public final class EventMentionProgressionPolicy {

    public static final String VERSION = "event-mention-progression-v2";

    public ProgressionDecision evaluate(EventMention mention) {
        Objects.requireNonNull(mention, "mention must not be null");
        return switch (mention.modality()) {
            case OCCURRED, ONGOING ->
                new ProgressionDecision(MentionDisposition.RESOLVE, "Source presents the event as actual", VERSION);
            case PLANNED ->
                new ProgressionDecision(MentionDisposition.RESOLVE, "Source presents the event as planned", VERSION);
            case POSSIBLE -> retained("Source presents the event as possible");
            case DENIED -> retained("Source explicitly denies the event");
        };
    }

    private ProgressionDecision retained(String reason) {
        return new ProgressionDecision(MentionDisposition.RETAIN_ONLY, reason, VERSION);
    }
}
