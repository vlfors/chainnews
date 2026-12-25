package dev.vlfors.chainnews.events.internal.adapter.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Guards against a silent pipeline stop: with extraction on, mentions are only turned into Events by the
 * resolution consumer, which exists only when embeddings and resolution messaging are enabled. If either is off,
 * this instance extracts and pays for mentions that never become Events, so health and readiness report DOWN and
 * startup logs an error naming the variables. Always registered (UP when extraction is off) so it can be a
 * member of the readiness group.
 */
@Component("eventResolution")
class EventResolutionReadinessIndicator implements HealthIndicator {
    private static final Logger log = LoggerFactory.getLogger(EventResolutionReadinessIndicator.class);

    static final String EMBEDDING_DISABLED = "EMBEDDING_DISABLED";
    static final String RESOLUTION_MESSAGING_DISABLED = "RESOLUTION_MESSAGING_DISABLED";

    private final List<String> problems;

    EventResolutionReadinessIndicator(
            @Value("${chainnews.events.extraction.enabled:false}") boolean extractionEnabled,
            @Value("${chainnews.events.embedding.enabled:false}") boolean embeddingEnabled,
            @Value("${chainnews.events.resolution.messaging.enabled:true}") boolean resolutionMessagingEnabled) {
        this.problems = problems(extractionEnabled, embeddingEnabled, resolutionMessagingEnabled);
        if (!problems.isEmpty()) {
            log.error(
                    "Event extraction is enabled but extracted mentions will not become Events ({}): set "
                            + "CHAINNEWS_EVENT_EMBEDDING_ENABLED=true with CHAINNEWS_EVENT_EMBEDDING_* and keep "
                            + "CHAINNEWS_EVENT_RESOLUTION_MESSAGING_ENABLED=true, or disable extraction",
                    problems);
        }
    }

    static List<String> problems(
            boolean extractionEnabled, boolean embeddingEnabled, boolean resolutionMessagingEnabled) {
        var result = new ArrayList<String>();
        if (!extractionEnabled) return List.of();
        if (!embeddingEnabled) result.add(EMBEDDING_DISABLED);
        if (!resolutionMessagingEnabled) result.add(RESOLUTION_MESSAGING_DISABLED);
        return List.copyOf(result);
    }

    @Override
    public Health health() {
        return problems.isEmpty()
                ? Health.up().build()
                : Health.down().withDetail("reasons", problems).build();
    }
}
