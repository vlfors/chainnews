package dev.vlfors.chainnews.graph.internal.adapter.configuration;

import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.stereotype.Component;

/** Idempotently installs the Neo4j schema after infrastructure is ready. */
@Component
@ConditionalOnProperty(prefix = "chainnews.graph", name = "eager-schema-initialization", havingValue = "true")
class GraphProjectionBootstrap {
    private final GraphProjectionStore store;

    GraphProjectionBootstrap(GraphProjectionStore store) {
        this.store = store;
    }

    @EventListener(ApplicationReadyEvent.class)
    void initialize() {
        store.ensureSchema();
    }
}
