package dev.vlfors.chainnews.events.internal.application.port;

/**
 * Base type for model responses that cannot cross the extraction boundary.
 */
public abstract class EventExtractionResponseException extends EventExtractionException {

    protected EventExtractionResponseException(String message) {
        super(message);
    }
}
