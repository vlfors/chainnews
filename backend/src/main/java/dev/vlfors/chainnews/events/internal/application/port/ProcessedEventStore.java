package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.ConsumedEvent;

import java.time.Instant;

public interface ProcessedEventStore {

    boolean claim(ConsumedEvent event, Instant processedAt);
}
