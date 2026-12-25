package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;

/**
 * Signals a mismatch between the validated response schema and decoder model.
 */
public final class EventExtractionResponseDecodingException extends EventExtractionResponseException {

    EventExtractionResponseDecodingException() {
        super("Validated LLM response could not be decoded");
    }
}
