package dev.vlfors.chainnews.events.internal.adapter.llm;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;

import java.util.List;

/**
 * Signals that an LLM response cannot cross the JSON Schema boundary.
 */
public final class InvalidEventExtractionResponseException extends EventExtractionResponseException {

    private static final int MAX_VIOLATIONS_IN_MESSAGE = 10;
    private static final int MAX_VIOLATION_LENGTH = 300;

    private final List<String> violations;

    InvalidEventExtractionResponseException(List<String> violations) {
        super(message(violations));
        this.violations = List.copyOf(violations);
    }

    public List<String> violations() {
        return violations;
    }

    private static String message(List<String> violations) {
        if (violations == null || violations.isEmpty()) {
            throw new IllegalArgumentException("violations must contain at least one item");
        }
        var details = violations.stream()
                .limit(MAX_VIOLATIONS_IN_MESSAGE)
                .map(InvalidEventExtractionResponseException::bounded)
                .reduce((left, right) -> left + "; " + right)
                .orElse("unknown violation");
        if (violations.size() > MAX_VIOLATIONS_IN_MESSAGE) {
            details += "; ... " + (violations.size() - MAX_VIOLATIONS_IN_MESSAGE) + " more";
        }
        return "LLM response violates event extraction response schema (" + violations.size() + " violation(s)): "
                + details;
    }

    private static String bounded(String violation) {
        var value = String.valueOf(violation).replace('\n', ' ').replace('\r', ' ');
        return value.length() <= MAX_VIOLATION_LENGTH ? value : value.substring(0, MAX_VIOLATION_LENGTH) + "...";
    }
}
