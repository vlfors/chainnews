package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Conservative repair for a coverage pass that repeats a planned event as an occurred announcement. */
final class EventMentionDraftMergePolicy {
    private static final Set<String> ANNOUNCEMENT =
            Set.of("announce", "announced", "announcement", "said", "reported", "stated");
    private static final Set<String> PLAN =
            Set.of("will", "plan", "plans", "planned", "intend", "intends", "scheduled");
    private static final Set<String> IGNORED =
            Set.of("a", "an", "the", "to", "of", "on", "in", "at", "by", "for", "and", "make", "made");

    private EventMentionDraftMergePolicy() {}

    static Optional<EventMentionDraft> preferPlannedContent(EventMentionDraft left, EventMentionDraft right) {
        var occurred = left.modality() == EventModality.OCCURRED
                ? left
                : right.modality() == EventModality.OCCURRED ? right : null;
        var planned = left.modality() == EventModality.PLANNED
                ? left
                : right.modality() == EventModality.PLANNED ? right : null;
        if (occurred == null || planned == null || !sameKind(occurred, planned) || !sameEvidence(occurred, planned))
            return Optional.empty();
        var occurredTokens = tokens(occurred.statement());
        var plannedTokens = tokens(planned.statement());
        if (occurredTokens.stream().noneMatch(ANNOUNCEMENT::contains)
                || plannedTokens.stream().noneMatch(PLAN::contains)) return Optional.empty();
        var occurredContent = contentTokens(occurredTokens);
        var plannedContent = contentTokens(plannedTokens);
        if (occurredContent.size() < 2 || plannedContent.size() < 2) return Optional.empty();
        var common = occurredContent.stream().filter(plannedContent::contains).count();
        var union = new HashSet<>(occurredContent);
        union.addAll(plannedContent);
        return common * 4 >= union.size() * 3 ? Optional.of(planned) : Optional.empty();
    }

    private static boolean sameKind(EventMentionDraft left, EventMentionDraft right) {
        if (left.type() != null || right.type() != null) return left.type() == right.type();
        return left.rawTypeLabel().equalsIgnoreCase(right.rawTypeLabel());
    }

    private static boolean sameEvidence(EventMentionDraft left, EventMentionDraft right) {
        if (left.evidence() == null || right.evidence() == null) return false;
        var leftSegments = left.evidence().stream()
                .map(EvidenceReferenceDraft::segmentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        var rightSegments = right.evidence().stream()
                .map(EvidenceReferenceDraft::segmentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return !leftSegments.isEmpty() && !Collections.disjoint(leftSegments, rightSegments);
    }

    private static Set<String> contentTokens(Set<String> tokens) {
        var result = new HashSet<>(tokens);
        result.removeAll(ANNOUNCEMENT);
        result.removeAll(PLAN);
        result.removeAll(IGNORED);
        return Set.copyOf(result);
    }

    private static Set<String> tokens(String statement) {
        if (statement == null) return Set.of();
        var result = new HashSet<String>();
        for (var token : statement.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!token.isBlank()) result.add(token);
        }
        return Set.copyOf(result);
    }
}
