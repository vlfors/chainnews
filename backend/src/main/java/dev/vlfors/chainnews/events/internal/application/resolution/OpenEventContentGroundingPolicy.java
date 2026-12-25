package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;

/**
 * Allows an open-label mention to found a provisional Event when its identity is
 * grounded by a literal event trigger even though entity and time resolution
 * have not produced structured identity facts yet.
 *
 * <p>Reporting and statement events use the same identity rule. Whether a
 * causal proposition must bind to the statement or to its asserted content is
 * a later proposition-binding decision and must not suppress the Event here.</p>
 */
public final class OpenEventContentGroundingPolicy {

    public static final String VERSION = "open-event-content-grounding-v1";

    private OpenEventContentGroundingPolicy() {}

    public static boolean grounded(EventMention mention) {
        if (mention == null || mention.classified() || mention.trigger() == null) return false;
        var trigger = mention.trigger();
        return mention.evidence().contains(trigger.evidence())
                && trigger.text().codePoints().anyMatch(Character::isLetterOrDigit);
    }
}
