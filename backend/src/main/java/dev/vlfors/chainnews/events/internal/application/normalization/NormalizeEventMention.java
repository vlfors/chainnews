package dev.vlfors.chainnews.events.internal.application.normalization;

import dev.vlfors.chainnews.events.internal.application.embedding.EventMentionNotFoundException;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;
import dev.vlfors.chainnews.events.internal.application.port.EventMentionNormalizationStore;
import dev.vlfors.chainnews.events.internal.application.port.PersistedEventMentionReader;

import java.util.Objects;
import java.util.UUID;

public final class NormalizeEventMention {

    private final PersistedEventMentionReader mentionReader;
    private final EventMentionNormalizationStore store;
    private final EventMentionNormalizer normalizer;
    private final EventMentionNormalizationDescriptor descriptor;

    public NormalizeEventMention(
            PersistedEventMentionReader mentionReader,
            EventMentionNormalizationStore store,
            EventMentionNormalizer normalizer,
            EventMentionNormalizationDescriptor descriptor) {
        this.mentionReader = Objects.requireNonNull(mentionReader);
        this.store = Objects.requireNonNull(store);
        this.normalizer = Objects.requireNonNull(normalizer);
        this.descriptor = Objects.requireNonNull(descriptor);
    }

    public NormalizedEventMention execute(UUID mentionId, MentionEntityResolutionBatch entityResolutions) {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        var persisted =
                mentionReader.findById(mentionId).orElseThrow(() -> new EventMentionNotFoundException(mentionId));
        return store.saveIfAbsent(normalizer.normalize(persisted, entityResolutions, descriptor));
    }
}
