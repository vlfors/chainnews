package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

/**
 * Lifecycle of a canonical Event, ordered from least to most advanced.
 *
 * <p>The lifecycle is an aggregate, not a candidate check: it is the maximum
 * over every contributing mention and never moves backwards.</p>
 */
public enum EventLifecycleStatus {
    PLANNED,
    ONGOING,
    OCCURRED;

    public static EventLifecycleStatus from(EventModality modality) {
        Objects.requireNonNull(modality, "modality must not be null");
        return switch (modality) {
            case PLANNED -> PLANNED;
            case ONGOING -> ONGOING;
            case OCCURRED -> OCCURRED;
            case POSSIBLE, DENIED ->
                throw new IllegalArgumentException(modality + " mentions cannot define an Event lifecycle");
        };
    }

    public EventLifecycleStatus advance(EventLifecycleStatus other) {
        Objects.requireNonNull(other, "other must not be null");
        return other.ordinal() > ordinal() ? other : this;
    }

    /** Never returns a status lower than {@code current}. */
    public static EventLifecycleStatus aggregate(
            Optional<EventLifecycleStatus> current, Collection<EventModality> modalities) {
        Objects.requireNonNull(current, "current must not be null");
        Objects.requireNonNull(modalities, "modalities must not be null");
        var result = current.orElse(null);
        for (var modality : modalities) {
            var status = from(modality);
            result = result == null ? status : result.advance(status);
        }
        if (result == null) {
            throw new IllegalArgumentException("lifecycle requires a current status or a mention modality");
        }
        return result;
    }
}
