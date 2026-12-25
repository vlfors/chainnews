package dev.vlfors.chainnews.events.internal.application.classification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;

import java.util.Objects;
import java.util.UUID;

/** A versioned proposal that maps a retained raw type label to the canonical ontology. */
public record EventMentionClassification(
        UUID mentionId, EventType mappedType, State state, String reasonCode, String policyVersion) {
    public EventMentionClassification(UUID mentionId, EventType mappedType, String reasonCode, String policyVersion) {
        this(mentionId, mappedType, State.MAPPED, reasonCode, policyVersion);
    }

    public static EventMentionClassification unmapped(UUID mentionId, String reasonCode, String policyVersion) {
        return new EventMentionClassification(mentionId, null, State.UNMAPPED, reasonCode, policyVersion);
    }

    public static EventMentionClassification disputed(UUID mentionId, String reasonCode, String policyVersion) {
        return new EventMentionClassification(mentionId, null, State.DISPUTED, reasonCode, policyVersion);
    }

    public EventMentionClassification {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(state, "state must not be null");
        if ((state == State.MAPPED) != (mappedType != null)) {
            throw new IllegalArgumentException("only MAPPED classification may contain mappedType");
        }
        reasonCode = text(reasonCode, "reasonCode");
        policyVersion = text(policyVersion, "policyVersion");
    }

    public enum State {
        MAPPED,
        UNMAPPED,
        DISPUTED
    }

    private static String text(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
}
