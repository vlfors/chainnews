package dev.vlfors.chainnews.events.causalcontext;

import java.util.Objects;
import java.util.UUID;

/** Two distinct canonical Events whose relation claims are requested, in either direction. */
public record EventPairRequest(UUID firstEventId, UUID secondEventId) {
    public EventPairRequest {
        Objects.requireNonNull(firstEventId, "firstEventId must not be null");
        Objects.requireNonNull(secondEventId, "secondEventId must not be null");
        if (firstEventId.equals(secondEventId)) {
            throw new IllegalArgumentException("a pair joins two distinct Events");
        }
    }
}
