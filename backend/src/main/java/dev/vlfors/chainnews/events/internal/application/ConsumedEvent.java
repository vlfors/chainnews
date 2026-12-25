package dev.vlfors.chainnews.events.internal.application;

import java.util.Objects;
import java.util.UUID;

public record ConsumedEvent(String consumerName, UUID eventId, String eventType) {
    public ConsumedEvent {
        consumerName = requireText(consumerName, "consumerName");
        Objects.requireNonNull(eventId, "eventId must not be null");
        eventType = requireText(eventType, "eventType");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
