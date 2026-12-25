package dev.vlfors.chainnews.events.internal.adapter.observability;

import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModelUsageTelemetryTest {

    @Test
    void countsCallsAndKnownTokenPartsByStageWithoutIdentifiers() {
        var registry = new SimpleMeterRegistry();
        var telemetry = new ModelUsageTelemetry(registry);

        telemetry.recorded(ModelUsageTelemetry.EXTRACTION, new ModelTokenUsage(900, 150, null), 2);
        telemetry.recorded(ModelUsageTelemetry.EMBEDDING, null, 1);

        assertThat(registry.counter("chainnews.events.model.calls", "stage", "extraction")
                        .count())
                .isEqualTo(2);
        assertThat(registry.counter("chainnews.events.model.tokens", "stage", "extraction", "kind", "input")
                        .count())
                .isEqualTo(900);
        assertThat(registry.counter("chainnews.events.model.tokens", "stage", "extraction", "kind", "output")
                        .count())
                .isEqualTo(150);
        assertThat(registry.find("chainnews.events.model.tokens")
                        .tag("kind", "cached_input")
                        .counter())
                .as("an unknown part is not counted as zero")
                .isNull();
        assertThat(registry.counter("chainnews.events.model.calls", "stage", "embedding")
                        .count())
                .isEqualTo(1);
        assertThat(registry.getMeters())
                .allSatisfy(meter -> assertThat(meter.getId().getTags())
                        .allSatisfy(tag -> assertThat(tag.getKey()).isIn("stage", "kind")));
    }
}
