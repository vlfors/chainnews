package dev.vlfors.chainnews.graph.internal.adapter.messaging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Resolved topic subscriptions shared by graph delivery, the outbox barrier and Kafka replay. */
@Component
public final class GraphProjectionTopics {
    private final Map<String, List<String>> subscriptions;
    private final List<String> all;

    public GraphProjectionTopics(
            @Value("${chainnews.graph.messaging.event-topic:event-graph-snapshot.changed.v1}") String eventTopic,
            @Value("${chainnews.graph.messaging.model-review-topic:causal-model-review.completed.v1}")
                    String reviewTopic) {
        subscriptions = Map.of(
                "events", List.of(eventTopic),
                "relations", List.of("relation.accepted.v1", "relation.superseded.v1", "relation.revoked.v1"),
                "paths", List.of("mediated-causal-path.changed.v1"),
                "reviews", List.of(reviewTopic),
                "pendingSol", List.of("causal-model-review.pending-sol.v1"),
                "decisions", List.of("causal-decision.completed.v1"));
        all = subscriptions.values().stream()
                .flatMap(List::stream)
                .distinct()
                .sorted()
                .toList();
    }

    /** Used by the Kafka listener declarations. */
    public List<String> subscription(String name) {
        return Objects.requireNonNull(subscriptions.get(name), "unknown graph subscription: " + name);
    }

    public List<String> all() {
        return all;
    }
}
