package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

@Component
class OutboxMetrics {

    private final Counter published;
    private final Counter failed;
    private final Counter dead;
    private final Counter leaseLost;
    private final Timer publishLatency;
    private final AtomicLong pending = new AtomicLong();

    OutboxMetrics(MeterRegistry meterRegistry) {
        published = counter(meterRegistry, "outbox.events.published", "Published outbox events");
        failed = counter(meterRegistry, "outbox.events.failed", "Failed publication attempts");
        dead = counter(meterRegistry, "outbox.events.dead", "Events moved to DEAD");
        leaseLost = counter(
                meterRegistry, "outbox.lease.lost", "Outbox events whose lease was lost before publication completed");
        publishLatency = Timer.builder("outbox.publish.latency")
                .description("Time from outbox creation or last requeue to confirmed Kafka publication")
                .register(meterRegistry);
        Gauge.builder("outbox.events.pending", pending, AtomicLong::get)
                .description("Outbox events currently waiting in PENDING")
                .register(meterRegistry);
    }

    void published(Instant queuedAt, Instant publishedAt) {
        published.increment();
        publishLatency.record(nonNegativeDuration(queuedAt, publishedAt));
    }

    void failed(boolean movedToDead) {
        failed.increment();
        if (movedToDead) {
            dead.increment();
        }
    }

    void leaseLost() {
        leaseLost.increment();
    }

    void pending(long value) {
        pending.set(value);
    }

    private Counter counter(MeterRegistry registry, String name, String description) {
        return Counter.builder(name).description(description).register(registry);
    }

    private Duration nonNegativeDuration(Instant start, Instant end) {
        if (end.isBefore(start)) {
            return Duration.ZERO;
        }
        return Duration.between(start, end);
    }
}
