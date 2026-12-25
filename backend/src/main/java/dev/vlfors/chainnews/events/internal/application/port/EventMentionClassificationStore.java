package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.classification.EventMentionClassification;

/** Persists classification history and publishes resolution work atomically. */
public interface EventMentionClassificationStore {
    Result classify(EventMentionClassification classification);

    enum Result {
        APPLIED,
        UNCHANGED
    }
}
