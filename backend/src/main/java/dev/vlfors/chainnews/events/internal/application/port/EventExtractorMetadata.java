package dev.vlfors.chainnews.events.internal.application.port;

import java.util.Objects;

/**
 * Technology-neutral identifiers needed to reproduce an extraction run.
 */
public record EventExtractorMetadata(
        String adapterVersion, String promptVersion, String schemaVersion, String model, String repairVersion) {

    public EventExtractorMetadata {
        adapterVersion = requireText(adapterVersion, "adapterVersion");
        promptVersion = requireText(promptVersion, "promptVersion");
        schemaVersion = requireText(schemaVersion, "schemaVersion");
        model = requireText(model, "model");
        repairVersion = requireText(repairVersion, "repairVersion");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var normalized = value.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return normalized;
    }
}
