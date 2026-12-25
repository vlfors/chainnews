package dev.vlfors.chainnews.events.internal.application.embedding;

import dev.vlfors.chainnews.events.internal.application.extraction.EventMention;
import dev.vlfors.chainnews.events.internal.application.resolution.time.PublicationContext;

import java.util.Objects;
import java.util.UUID;

/**
 * A raw event mention together with its durable database identity.
 *
 * <p>{@code publication} is the source article context, or {@code null} when
 * it is not available; relative time expressions then stay unresolved.
 * {@code restatedCause} is true when the same extraction run states a
 * non-negated relation claim with this mention as the cause.</p>
 */
public record PersistedEventMention(
        UUID mentionId,
        UUID extractionRunId,
        EventMention mention,
        PublicationContext publication,
        boolean restatedCause,
        String classificationState,
        long classificationVersion) {

    public PersistedEventMention {
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(extractionRunId, "extractionRunId must not be null");
        Objects.requireNonNull(mention, "mention must not be null");
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (classificationState.isEmpty() || classificationVersion <= 0) {
            throw new IllegalArgumentException("classification metadata must be present");
        }
    }

    public PersistedEventMention(
            UUID mentionId,
            UUID extractionRunId,
            EventMention mention,
            PublicationContext publication,
            boolean restatedCause) {
        this(
                mentionId,
                extractionRunId,
                mention,
                publication,
                restatedCause,
                mention.classified() ? "MAPPED" : "UNCLASSIFIED",
                1);
    }

    public PersistedEventMention(
            UUID mentionId, UUID extractionRunId, EventMention mention, PublicationContext publication) {
        this(mentionId, extractionRunId, mention, publication, false);
    }

    public PersistedEventMention(UUID mentionId, UUID extractionRunId, EventMention mention) {
        this(mentionId, extractionRunId, mention, null, false);
    }
}
