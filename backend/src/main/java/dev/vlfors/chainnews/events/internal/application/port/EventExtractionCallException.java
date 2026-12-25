package dev.vlfors.chainnews.events.internal.application.port;

import java.util.Objects;

/**
 * Signals that the configured extraction model could not complete a call.
 */
public final class EventExtractionCallException extends EventExtractionException {

    public EventExtractionCallException(Throwable cause) {
        super("Event extraction model call failed", Objects.requireNonNull(cause, "cause must not be null"));
    }
}
