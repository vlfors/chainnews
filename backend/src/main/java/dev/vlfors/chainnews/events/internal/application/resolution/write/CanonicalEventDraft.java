package dev.vlfors.chainnews.events.internal.application.resolution.write;

import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.ConfirmedIdentityFacts;
import dev.vlfors.chainnews.events.internal.application.resolution.verification.EventLifecycleStatus;

import java.util.Objects;
import java.util.UUID;

/** Canonical state used only when a CREATE_NEW decision is persisted. */
public record CanonicalEventDraft(
        UUID eventId,
        EventType eventType,
        NormalizedEventTime time,
        ConfirmedIdentityFacts identities,
        EventLifecycleStatus lifecycle,
        String constraintsVersion,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {

    public CanonicalEventDraft {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(time, "time must not be null");
        Objects.requireNonNull(identities, "identities must not be null");
        Objects.requireNonNull(lifecycle, "lifecycle must not be null");
        constraintsVersion = requireText(constraintsVersion, "constraintsVersion");
        rawTypeLabel = rawTypeLabel == null && eventType != null
                ? eventType.name()
                : requireText(rawTypeLabel, "rawTypeLabel");
        classificationState = requireText(classificationState, "classificationState");
        if (classificationVersion <= 0 || (eventType != null) != "MAPPED".equals(classificationState)) {
            throw new IllegalArgumentException("invalid classification metadata");
        }
    }

    public CanonicalEventDraft(
            UUID eventId,
            EventType eventType,
            NormalizedEventTime time,
            ConfirmedIdentityFacts identities,
            EventLifecycleStatus lifecycle,
            String constraintsVersion) {
        this(
                eventId,
                eventType,
                time,
                identities,
                lifecycle,
                constraintsVersion,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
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
