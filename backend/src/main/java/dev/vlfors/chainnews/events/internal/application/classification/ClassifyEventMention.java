package dev.vlfors.chainnews.events.internal.application.classification;

import dev.vlfors.chainnews.events.internal.application.port.EventMentionClassificationStore;

import java.util.Objects;

/** Classifies a retained mention without re-reading or re-ingesting its source article. */
public final class ClassifyEventMention {
    private final EventMentionClassificationStore store;

    public ClassifyEventMention(EventMentionClassificationStore store) {
        this.store = Objects.requireNonNull(store, "store must not be null");
    }

    public EventMentionClassificationStore.Result execute(EventMentionClassification classification) {
        return store.classify(Objects.requireNonNull(classification, "classification must not be null"));
    }
}
