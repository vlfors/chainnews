package dev.vlfors.chainnews.events.internal.application.normalization;

import java.util.UUID;

public final class NormalizedEventMentionNotFoundException extends RuntimeException {

    public NormalizedEventMentionNotFoundException(UUID mentionId, EventMentionNormalizationDescriptor descriptor) {
        super("Normalized event mention not found: " + mentionId
                + " [" + descriptor.normalizationVersion()
                + ", " + descriptor.entityResolutionVersion() + "]");
    }
}
