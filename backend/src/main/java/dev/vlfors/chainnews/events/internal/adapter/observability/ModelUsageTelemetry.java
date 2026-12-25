package dev.vlfors.chainnews.events.internal.adapter.observability;

import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Provider-reported token usage of the `events` model calls (REL-32): {@code chainnews.events.model.tokens}
 * by {@code stage} (extraction, embedding) and {@code kind} (input, output, cached_input), plus
 * {@code chainnews.events.model.calls} by stage. Only stored results count, after commit; labels never carry
 * identifiers.
 */
@Component
public class ModelUsageTelemetry {
    public static final String EXTRACTION = "extraction";
    public static final String EMBEDDING = "embedding";

    private final MeterRegistry registry;

    public ModelUsageTelemetry(MeterRegistry registry) {
        this.registry = registry;
    }

    /** For adapters built outside Spring, such as focused adapter tests. */
    public static ModelUsageTelemetry detached() {
        return new ModelUsageTelemetry(new SimpleMeterRegistry());
    }

    public void recorded(String stage, ModelTokenUsage usage, int calls) {
        afterCommit(() -> {
            registry.counter("chainnews.events.model.calls", "stage", stage).increment(calls);
            if (usage == null) return;
            add(stage, "input", usage.inputTokens());
            add(stage, "output", usage.outputTokens());
            add(stage, "cached_input", usage.cachedInputTokens());
        });
    }

    private void add(String stage, String kind, Integer tokens) {
        if (tokens != null)
            registry.counter("chainnews.events.model.tokens", "stage", stage, "kind", kind)
                    .increment(tokens);
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
