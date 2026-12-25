package dev.vlfors.chainnews.events.internal.application.normalization;

import dev.vlfors.chainnews.events.internal.application.embedding.PersistedEventMention;
import dev.vlfors.chainnews.events.internal.application.entity.MentionEntityResolutionBatch;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.resolution.time.EventTimeNormalizer;
import dev.vlfors.chainnews.events.internal.application.resolution.time.NormalizedEventTime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class EventMentionNormalizer {

    private final EventDescriptionNormalizer descriptionNormalizer;
    private final EventTimeNormalizer timeNormalizer;

    public EventMentionNormalizer(
            EventDescriptionNormalizer descriptionNormalizer, EventTimeNormalizer timeNormalizer) {
        this.descriptionNormalizer = Objects.requireNonNull(descriptionNormalizer);
        this.timeNormalizer = Objects.requireNonNull(timeNormalizer);
    }

    public NormalizedEventMention normalize(
            PersistedEventMention persisted,
            MentionEntityResolutionBatch entityResolutions,
            EventMentionNormalizationDescriptor descriptor) {
        Objects.requireNonNull(persisted, "persisted must not be null");
        Objects.requireNonNull(entityResolutions, "entityResolutions must not be null");
        Objects.requireNonNull(descriptor, "descriptor must not be null");
        if (!persisted.mentionId().equals(entityResolutions.mentionId())) {
            throw new IllegalArgumentException("entity resolutions belong to another mention");
        }
        if (!descriptor.entityResolutionVersion().equals(entityResolutions.algorithmVersion())) {
            throw new IllegalArgumentException("entity resolution version does not match descriptor");
        }
        var mention = persisted.mention();
        if (mention.arguments().size() != entityResolutions.resolutions().size()) {
            throw new IllegalArgumentException("every mention argument must have an entity resolution");
        }
        var participants = new ArrayList<NormalizedEventArgument>();
        var locations = new ArrayList<NormalizedEventArgument>();
        for (int index = 0; index < mention.arguments().size(); index++) {
            var raw = mention.arguments().get(index);
            var resolution = entityResolutions.resolutions().get(index);
            if (resolution.argumentIndex() != index
                    || resolution.role() != raw.role()
                    || !resolution.sourceName().equals(raw.value())) {
                throw new IllegalArgumentException("entity resolution does not match argument " + index);
            }
            var normalized = new NormalizedEventArgument(
                    index, raw.role(), resolution.normalizedName(), resolution.status(), resolution.selectedEntityId());
            if (raw.role() == EventArgumentRole.LOCATION) {
                locations.add(normalized);
            } else {
                participants.add(normalized);
            }
        }
        var description = descriptionNormalizer.normalize(mention.statement());
        var trigger =
                Optional.ofNullable(mention.trigger()).map(value -> descriptionNormalizer.normalize(value.text()));
        var time = timeNormalizer.normalize(mention.time(), mention.modality(), persisted.publication());
        var canonical = canonicalForm(
                descriptor,
                mention.type() == null ? mention.rawTypeLabel() : mention.type().name(),
                persisted.classificationState(),
                persisted.classificationVersion(),
                description,
                mention.modality().name(),
                trigger,
                participants,
                locations,
                time);
        return new NormalizedEventMention(
                UUID.randomUUID(),
                persisted.mentionId(),
                descriptor,
                sha256(canonical),
                mention.type(),
                description,
                mention.modality(),
                trigger,
                participants,
                locations,
                time,
                mention.rawTypeLabel(),
                persisted.classificationState(),
                persisted.classificationVersion());
    }

    private static String canonicalForm(
            EventMentionNormalizationDescriptor descriptor,
            String eventType,
            String classificationState,
            long classificationVersion,
            String description,
            String modality,
            Optional<String> trigger,
            List<NormalizedEventArgument> participants,
            List<NormalizedEventArgument> locations,
            NormalizedEventTime time) {
        var value = new StringBuilder()
                .append("normalization-version=")
                .append(descriptor.normalizationVersion())
                .append('\n')
                .append("entity-resolution-version=")
                .append(descriptor.entityResolutionVersion())
                .append('\n')
                .append("type=")
                .append(eventType)
                .append('\n')
                .append("classification-state=")
                .append(classificationState)
                .append('\n')
                .append("classification-version=")
                .append(classificationVersion)
                .append('\n')
                .append("description=")
                .append(description)
                .append('\n')
                .append("modality=")
                .append(modality)
                .append('\n')
                .append("trigger=")
                .append(trigger.orElse("<unknown>"))
                .append('\n');
        appendArguments(value, "participant", participants);
        appendArguments(value, "location", locations);
        value.append("time-kind=")
                .append(time.sourceKind())
                .append('\n')
                .append("time-granularity=")
                .append(time.sourceGranularity())
                .append('\n')
                .append("time-start=")
                .append(time.interval()
                        .map(interval -> interval.startInclusive().toString())
                        .orElse("<unknown>"))
                .append('\n')
                .append("time-end=")
                .append(time.interval()
                        .map(interval -> interval.endExclusive().toString())
                        .orElse("<unknown>"));
        return value.toString();
    }

    private static void appendArguments(StringBuilder value, String prefix, List<NormalizedEventArgument> arguments) {
        for (var argument : arguments) {
            value.append(prefix)
                    .append('[')
                    .append(argument.argumentIndex())
                    .append("]=")
                    .append(argument.role())
                    .append('|')
                    .append(argument.normalizedName())
                    .append('|')
                    .append(argument.resolutionStatus())
                    .append('|')
                    .append(argument.selectedEntityId().map(UUID::toString).orElse("<none>"))
                    .append('\n');
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
