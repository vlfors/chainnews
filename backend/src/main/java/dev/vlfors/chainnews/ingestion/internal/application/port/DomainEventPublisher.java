package dev.vlfors.chainnews.ingestion.internal.application.port;

import dev.vlfors.chainnews.ingestion.internal.application.event.NewsReceived;

/**
 * Outbound port for recording domain events within the caller's transaction.
 */
@FunctionalInterface
public interface DomainEventPublisher {

    void publish(NewsReceived event);
}
