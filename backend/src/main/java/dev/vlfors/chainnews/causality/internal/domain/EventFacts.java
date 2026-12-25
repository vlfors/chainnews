package dev.vlfors.chainnews.causality.internal.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Canonical facts of an Event at an exact facts version, validated against closed catalogs. */
public record EventFacts(
        UUID eventId,
        long factsVersion,
        String factsFingerprint,
        String eventType,
        EventTime time,
        List<Entity> entities) {
    public EventFacts {
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (factsVersion <= 0) throw new IllegalArgumentException("factsVersion must be positive");
        CausalFingerprint.require(factsFingerprint, "factsFingerprint");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(time, "time must not be null");
        entities = List.copyOf(entities);
    }

    /** Opaque entity: portable policy key and role; no names reach the prompt. */
    public record Entity(String policyKey, String role) {}
}
