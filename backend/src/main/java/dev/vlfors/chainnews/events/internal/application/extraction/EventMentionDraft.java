package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.List;
import java.util.Objects;

/**
 * An unvalidated, source-bound event mention proposed by an extractor.
 */
public record EventMentionDraft(
        EventType type,
        String statement,
        EventModality modality,
        TriggerDraft trigger,
        List<EventArgumentDraft> arguments,
        MentionedTimeDraft time,
        List<EvidenceReferenceDraft> evidence,
        String rawTypeLabel) {
    public EventMentionDraft(
            EventType type,
            String statement,
            EventModality modality,
            TriggerDraft trigger,
            List<EventArgumentDraft> arguments,
            MentionedTimeDraft time,
            List<EvidenceReferenceDraft> evidence) {
        this(type, statement, modality, trigger, arguments, time, evidence, type == null ? null : type.name());
    }

    public EventMentionDraft {
        Objects.requireNonNull(modality, "modality must not be null");
        arguments = arguments == null ? null : List.copyOf(arguments);
        Objects.requireNonNull(time, "time must not be null");
        evidence = evidence == null ? null : List.copyOf(evidence);
        rawTypeLabel = rawTypeLabel == null && type != null ? type.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        if (rawTypeLabel.isEmpty() || rawTypeLabel.length() > 128) {
            throw new IllegalArgumentException("rawTypeLabel must contain 1..128 characters");
        }
    }
}
