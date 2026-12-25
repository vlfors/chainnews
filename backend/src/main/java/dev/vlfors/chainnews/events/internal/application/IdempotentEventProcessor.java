package dev.vlfors.chainnews.events.internal.application;

import dev.vlfors.chainnews.events.internal.application.port.ProcessedEventStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Objects;

/**
 * Runs a PostgreSQL-backed consumer side effect at most once per
 * (consumerName, eventId). The inbox claim and the side effect share one local
 * transaction: an exception rolls both back so Kafka may retry safely.
 */
@Service
public class IdempotentEventProcessor {

    private final ProcessedEventStore processedEvents;
    private final Clock clock;

    public IdempotentEventProcessor(ProcessedEventStore processedEvents, Clock clock) {
        this.processedEvents = processedEvents;
        this.clock = clock;
    }

    @Transactional
    public boolean process(ConsumedEvent event, Runnable sideEffect) {
        Objects.requireNonNull(event, "event must not be null");
        Objects.requireNonNull(sideEffect, "sideEffect must not be null");
        if (!processedEvents.claim(event, clock.instant())) {
            return false;
        }
        sideEffect.run();
        return true;
    }
}
