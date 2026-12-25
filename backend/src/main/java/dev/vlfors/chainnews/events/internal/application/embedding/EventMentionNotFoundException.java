package dev.vlfors.chainnews.events.internal.application.embedding;

import java.util.UUID;

public final class EventMentionNotFoundException extends RuntimeException {

    public EventMentionNotFoundException(UUID mentionId) {
        super("Event mention not found: " + mentionId);
    }
}
