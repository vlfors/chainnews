package dev.vlfors.chainnews.events.internal.application.normalization;

import java.util.Objects;

public record EventMentionNormalizationDescriptor(String normalizationVersion, String entityResolutionVersion) {
    public EventMentionNormalizationDescriptor {
        normalizationVersion = requireText(normalizationVersion, "normalizationVersion");
        entityResolutionVersion = requireText(entityResolutionVersion, "entityResolutionVersion");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        var stripped = value.strip();
        if (stripped.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return stripped;
    }
}
