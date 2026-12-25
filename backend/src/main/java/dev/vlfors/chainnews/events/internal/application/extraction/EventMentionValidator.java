package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Applies deterministic checks to an event mention draft before it may move
 * further through the processing pipeline.
 */
public final class EventMentionValidator {

    private static final Pattern SEGMENT_ID = Pattern.compile("P[0-9]{3,}");
    private final EventTimeValidator timeValidator;

    public EventMentionValidator() {
        this(new EventTypeRolePolicy(), new EventTimeValidator());
    }

    EventMentionValidator(EventTypeRolePolicy rolePolicy, EventTimeValidator timeValidator) {
        Objects.requireNonNull(rolePolicy, "rolePolicy must not be null");
        this.timeValidator = Objects.requireNonNull(timeValidator, "timeValidator must not be null");
    }

    public EventMentionDraft validate(EventMentionDraft draft) {
        Objects.requireNonNull(draft, "draft must not be null");
        Objects.requireNonNull(draft.rawTypeLabel(), "rawTypeLabel must not be null");
        requireText(draft.statement(), "statement");
        Objects.requireNonNull(draft.modality(), "modality must not be null");

        var evidenceIds = validateEvidence(draft.evidence());
        validateTrigger(draft.trigger(), evidenceIds);
        validateArguments(draft.arguments(), evidenceIds);
        timeValidator.validate(draft.time(), evidenceIds);
        return draft;
    }

    public EventMentionDraft validate(EventMentionDraft draft, List<ArticleSegment> segments) {
        validate(draft);
        var segmentsById = indexSegments(segments);

        for (var evidence : draft.evidence()) {
            requireKnownSegment(evidence.segmentId(), segmentsById);
        }
        if (draft.trigger() != null) {
            requireLiteralText(draft.trigger().text(), draft.trigger().segmentId(), "trigger", segmentsById);
        }
        for (var argument : draft.arguments()) {
            requireLiteralText(argument.value(), argument.segmentId(), "argument", segmentsById);
        }
        timeValidator.validateSourceText(draft.time(), segmentsById);
        return draft;
    }

    private static Set<String> validateEvidence(List<EvidenceReferenceDraft> evidence) {
        Objects.requireNonNull(evidence, "evidence must not be null");
        if (evidence.isEmpty()) {
            throw new IllegalArgumentException("evidence must not be empty");
        }

        var ids = new HashSet<String>();
        for (var reference : evidence) {
            Objects.requireNonNull(reference, "evidence item must not be null");
            var segmentId = requireSegmentId(reference.segmentId(), "evidence segmentId");
            if (!ids.add(segmentId)) {
                throw new IllegalArgumentException("evidence contains duplicate segmentId: " + segmentId);
            }
        }
        return Set.copyOf(ids);
    }

    private static void validateTrigger(TriggerDraft trigger, Set<String> evidenceIds) {
        if (trigger == null) {
            return;
        }
        requireText(trigger.text(), "trigger text");
        var segmentId = requireSegmentId(trigger.segmentId(), "trigger segmentId");
        requireEvidenceSegment(segmentId, "trigger", evidenceIds);
    }

    private static void validateArguments(List<EventArgumentDraft> arguments, Set<String> evidenceIds) {
        Objects.requireNonNull(arguments, "arguments must not be null");
        for (var argument : arguments) {
            Objects.requireNonNull(argument, "argument must not be null");
            requireText(argument.rawRoleLabel(), "argument rawRoleLabel");
            requireText(argument.value(), "argument value");
            var segmentId = requireSegmentId(argument.segmentId(), "argument segmentId");
            requireEvidenceSegment(segmentId, "argument", evidenceIds);
        }
    }

    private static Map<String, ArticleSegment> indexSegments(List<ArticleSegment> segments) {
        Objects.requireNonNull(segments, "segments must not be null");
        var result = new HashMap<String, ArticleSegment>();
        for (var segment : segments) {
            Objects.requireNonNull(segment, "segment must not be null");
            var previous = result.put(segment.id(), segment);
            if (previous != null) {
                throw new IllegalArgumentException("segments contain duplicate id: " + segment.id());
            }
        }
        return Map.copyOf(result);
    }

    private static void requireKnownSegment(String segmentId, Map<String, ArticleSegment> segments) {
        if (!segments.containsKey(segmentId)) {
            throw new IllegalArgumentException("unknown evidence segmentId: " + segmentId);
        }
    }

    private static void requireLiteralText(
            String value, String segmentId, String field, Map<String, ArticleSegment> segments) {
        var segment = segments.get(segmentId);
        if (segment == null) {
            throw new IllegalArgumentException("unknown " + field + " segmentId: " + segmentId);
        }
        if (!segment.text().contains(value)) {
            throw new IllegalArgumentException(field + " must occur verbatim in segment " + segmentId);
        }
    }

    private static void requireEvidenceSegment(String segmentId, String field, Set<String> evidenceIds) {
        if (!evidenceIds.contains(segmentId)) {
            throw new IllegalArgumentException(field + " segmentId must be included in evidence");
        }
    }

    private static String requireSegmentId(String value, String name) {
        requireText(value, name);
        if (!SEGMENT_ID.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must match " + SEGMENT_ID.pattern());
        }
        return value;
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
