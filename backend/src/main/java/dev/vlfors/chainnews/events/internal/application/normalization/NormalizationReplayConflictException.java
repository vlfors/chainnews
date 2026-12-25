package dev.vlfors.chainnews.events.internal.application.normalization;

import java.util.UUID;

public final class NormalizationReplayConflictException extends RuntimeException {

    public NormalizationReplayConflictException(UUID mentionId, EventMentionNormalizationDescriptor descriptor) {
        super("Normalization replay produced different content: " + mentionId
                + " [" + descriptor.normalizationVersion()
                + ", " + descriptor.entityResolutionVersion() + "]");
    }
}
