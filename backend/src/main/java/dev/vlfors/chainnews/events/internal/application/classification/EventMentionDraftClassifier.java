package dev.vlfors.chainnews.events.internal.application.classification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventMentionDraft;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;

/**
 * Applies canonical classifications supplied by extraction and normalizes exact enum labels.
 * Novel raw labels are never classified through a growing hand-written alias table: they either
 * carry the extractor's semantic classification or remain open for type-independent processing.
 */
public final class EventMentionDraftClassifier {

    public static final String VERSION = "event-classification-semantic-output-v4";

    public EventMentionDraft classify(EventMentionDraft draft) {
        var type = draft.type() == null ? eventType(draft.rawTypeLabel()) : draft.type();
        var arguments = draft.arguments() == null
                ? null
                : draft.arguments().stream().map(this::classify).toList();
        return new EventMentionDraft(
                type,
                draft.statement(),
                draft.modality(),
                draft.trigger(),
                arguments,
                draft.time(),
                draft.evidence(),
                draft.rawTypeLabel());
    }

    private EventArgumentDraft classify(EventArgumentDraft argument) {
        if (argument == null) return null;
        var role = argument.role() == null ? argumentRole(argument.rawRoleLabel()) : argument.role();
        return new EventArgumentDraft(role, argument.value(), argument.segmentId(), argument.rawRoleLabel());
    }

    private static EventType eventType(String rawLabel) {
        var label = EventLabelNormalizer.normalize(rawLabel);
        return enumValue(EventType.class, label);
    }

    private static EventArgumentRole argumentRole(String rawLabel) {
        var label = EventLabelNormalizer.normalize(rawLabel);
        return enumValue(EventArgumentRole.class, label);
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
