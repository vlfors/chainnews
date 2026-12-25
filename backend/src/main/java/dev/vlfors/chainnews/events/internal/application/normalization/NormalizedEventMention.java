package dev.vlfors.chainnews.events.internal.application.normalization;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Immutable, versioned normalization snapshot derived from one raw mention. */
public record NormalizedEventMention(
        UUID normalizationId,
        UUID mentionId,
        EventMentionNormalizationDescriptor descriptor,
        String normalizationHash,
        EventType eventType,
        String description,
        EventModality modality,
        Optional<String> trigger,
        List<NormalizedEventArgument> participants,
        List<NormalizedEventArgument> locations,
        NormalizedEventTime time,
        String rawTypeLabel,
        String classificationState,
        long classificationVersion) {

    public static final String VERSION = "event-mention-normalization-v3";
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    public NormalizedEventMention {
        Objects.requireNonNull(normalizationId, "normalizationId must not be null");
        Objects.requireNonNull(mentionId, "mentionId must not be null");
        Objects.requireNonNull(descriptor, "descriptor must not be null");
        Objects.requireNonNull(normalizationHash, "normalizationHash must not be null");
        if (!SHA_256.matcher(normalizationHash).matches()) {
            throw new IllegalArgumentException("normalizationHash must be a lowercase SHA-256 value");
        }
        rawTypeLabel = rawTypeLabel == null && eventType != null ? eventType.name() : rawTypeLabel;
        rawTypeLabel = Objects.requireNonNull(rawTypeLabel, "rawTypeLabel must not be null")
                .strip();
        classificationState = Objects.requireNonNull(classificationState, "classificationState must not be null")
                .strip();
        if (rawTypeLabel.isEmpty() || classificationState.isEmpty() || classificationVersion <= 0) {
            throw new IllegalArgumentException("classification metadata must be present");
        }
        Objects.requireNonNull(description, "description must not be null");
        if (description.isBlank()) {
            throw new IllegalArgumentException("description must not be blank");
        }
        Objects.requireNonNull(modality, "modality must not be null");
        trigger = Objects.requireNonNull(trigger, "trigger must not be null");
        trigger.ifPresent(value -> {
            if (value.isBlank()) {
                throw new IllegalArgumentException("trigger must not be blank");
            }
        });
        participants = List.copyOf(Objects.requireNonNull(participants, "participants must not be null"));
        locations = List.copyOf(Objects.requireNonNull(locations, "locations must not be null"));
        if (participants.stream().anyMatch(argument -> argument.role() == EventArgumentRole.LOCATION)) {
            throw new IllegalArgumentException("participants must not contain LOCATION");
        }
        if (locations.stream().anyMatch(argument -> argument.role() != EventArgumentRole.LOCATION)) {
            throw new IllegalArgumentException("locations must contain only LOCATION");
        }
        Objects.requireNonNull(time, "time must not be null");
    }

    public NormalizedEventMention(
            UUID normalizationId,
            UUID mentionId,
            EventMentionNormalizationDescriptor descriptor,
            String normalizationHash,
            EventType eventType,
            String description,
            EventModality modality,
            Optional<String> trigger,
            List<NormalizedEventArgument> participants,
            List<NormalizedEventArgument> locations,
            NormalizedEventTime time) {
        this(
                normalizationId,
                mentionId,
                descriptor,
                normalizationHash,
                eventType,
                description,
                modality,
                trigger,
                participants,
                locations,
                time,
                eventType == null ? "UNCLASSIFIED" : eventType.name(),
                eventType == null ? "UNCLASSIFIED" : "MAPPED",
                1);
    }

    public String effectiveTypeLabel() {
        return eventType == null ? rawTypeLabel : eventType.name();
    }
}
