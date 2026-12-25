package dev.vlfors.chainnews.events.internal.application;

import dev.vlfors.chainnews.events.internal.application.port.ProcessedEventStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotentEventProcessorTest {

    @Test
    void skipsTheSideEffectWhenTheConsumerAlreadyProcessedTheEvent() {
        ProcessedEventStore store = (event, processedAt) -> false;
        var processor =
                new IdempotentEventProcessor(store, Clock.fixed(Instant.parse("2026-10-11T10:00:00Z"), ZoneOffset.UTC));
        var sideEffects = new AtomicInteger();
        var event = new ConsumedEvent("event-extractor-v1", UUID.randomUUID(), "news.received");

        assertThat(processor.process(event, sideEffects::incrementAndGet)).isFalse();
        assertThat(sideEffects).hasValue(0);
    }
}
