package dev.vlfors.chainnews.events.internal.adapter.llm;

import java.util.Objects;

/**
 * Provider-neutral messages and version metadata for one extraction request.
 */
public record EventExtractionPrompt(String promptVersion, String systemInstruction, String userMessage) {

    public EventExtractionPrompt {
        promptVersion = requireText(promptVersion, "promptVersion");
        systemInstruction = requireText(systemInstruction, "systemInstruction");
        userMessage = requireText(userMessage, "userMessage");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
