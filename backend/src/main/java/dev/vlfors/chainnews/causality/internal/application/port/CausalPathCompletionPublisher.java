package dev.vlfors.chainnews.causality.internal.application.port;

import dev.vlfors.chainnews.causality.causalpaths.CausalPathCompleted;

/** Transactional outbox boundary for completed path notifications. */
public interface CausalPathCompletionPublisher {
    void publish(CausalPathCompleted completed);
}
