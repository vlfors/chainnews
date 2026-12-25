package dev.vlfors.chainnews.events.internal.application.port;

import dev.vlfors.chainnews.events.internal.application.normalization.EventMentionNormalizationDescriptor;
import dev.vlfors.chainnews.events.internal.application.normalization.NormalizedEventMention;

import java.util.Optional;
import java.util.UUID;

public interface EventMentionNormalizationStore {

    Optional<NormalizedEventMention> find(UUID mentionId, EventMentionNormalizationDescriptor descriptor);

    NormalizedEventMention saveIfAbsent(NormalizedEventMention mention);
}
