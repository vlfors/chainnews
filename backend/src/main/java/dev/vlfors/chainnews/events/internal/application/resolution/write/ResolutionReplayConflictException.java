package dev.vlfors.chainnews.events.internal.application.resolution.write;

import java.util.UUID;

/** Same idempotency key was reused for a different semantic decision. */
public final class ResolutionReplayConflictException extends RuntimeException {

    public ResolutionReplayConflictException(UUID mentionId, String processingVersion) {
        super("Resolution processing key was reused with another decision: " + mentionId + ", " + processingVersion);
    }
}
