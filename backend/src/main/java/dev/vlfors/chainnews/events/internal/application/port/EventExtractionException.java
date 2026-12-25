package dev.vlfors.chainnews.events.internal.application.port;

/**
 * Base type for controlled failures crossing the event extractor boundary.
 */
public abstract class EventExtractionException extends RuntimeException {

    protected EventExtractionException(String message) {
        super(message);
    }

    protected EventExtractionException(String message, Throwable cause) {
        super(message, cause);
    }
}
