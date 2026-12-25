package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.event.EventMentionResolutionRequested;

/** Transactional boundary for scheduling resolution of a persisted mention. */
@FunctionalInterface
public interface EventMentionResolutionRequestPublisher {

    void publish(EventMentionResolutionRequested event);
}
