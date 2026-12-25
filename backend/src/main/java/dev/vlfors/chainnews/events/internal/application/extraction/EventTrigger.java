package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Objects;

/**
 * Optional literal expression in the source that denotes a verified mention.
 */
public record EventTrigger(String text, EvidenceReference evidence) {

    public EventTrigger {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("text must not be blank");
        }
        Objects.requireNonNull(evidence, "evidence must not be null");
        if (!evidence.text().contains(text)) {
            throw new IllegalArgumentException("text must occur verbatim in evidence");
        }
    }
}
