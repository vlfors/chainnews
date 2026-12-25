package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.Objects;
import java.util.UUID;

public record EventVersionKey(UUID eventId, long factsVersion, long membershipVersion) {
    public EventVersionKey {
        Objects.requireNonNull(eventId, "eventId must not be null");
    }
}
