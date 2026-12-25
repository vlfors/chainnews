package dev.vlfors.chainnews.graph.internal.application.port;

import java.time.Instant;

/**
 * Ensures graph notifications recorded during a rebuild are in the online stream before the replay
 * target is captured. Notifications recorded before {@code since} are covered by the exports and
 * never block a rebuild.
 */
@FunctionalInterface
public interface ProjectionNotificationBarrier {
    void awaitPublished(Instant since, Instant until);

    ProjectionNotificationBarrier NO_OP = (since, until) -> {};
}
