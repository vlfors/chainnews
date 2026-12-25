package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.event.CanonicalEventChanged;

/** Records canonical Event changes in the caller's transaction. */
public interface CanonicalEventChangePublisher {

    void publish(CanonicalEventChanged event);

    /**
     * Publishes the facts and graph snapshot of a new constraint snapshot when membership did not
     * change (the membership-versioned {@code canonical-event.changed.v1} must not be re-emitted).
     */
    void publishCandidateFacts(CanonicalEventChanged event);
}
