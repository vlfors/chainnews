package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;
import java.util.UUID;

public record EventContextRequest(UUID eventId, long eventFactsVersion, long membershipVersion) {
    public EventContextRequest {
        Objects.requireNonNull(eventId, "eventId must not be null");
        if (eventFactsVersion <= 0 || membershipVersion < 0) {
            throw new IllegalArgumentException("invalid requested Event versions");
        }
    }
}
