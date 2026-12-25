package dev.vlfors.chainnews.events.internal.application.resolution.write;

import java.util.UUID;

/** Signals that another processing version already resolved this mention. */
public final class MentionAlreadyAssignedException extends RuntimeException {

    public MentionAlreadyAssignedException(UUID mentionId) {
        super("Mention already has an active Event assignment: " + mentionId);
    }
}
