package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.classification.EventLabelNormalizer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Grounds local episode references before the ordinary canonical Event resolution. */
final class EpisodeContextGrounding {
    private final EventMentionValidator validator = new EventMentionValidator();

    List<EventMentionDraft> apply(
            List<EventMentionDraft> mentions, List<EpisodeReferenceDraft> proposals, List<ArticleSegment> segments) {
        if (proposals.isEmpty()) return mentions;

        var byId = new LinkedHashMap<String, ArticleSegment>();
        segments.forEach(segment -> byId.put(segment.id(), segment));
        var valid = mentions.stream().map(mention -> valid(mention, segments)).toList();
        var byMention = proposals.stream().collect(Collectors.groupingBy(EpisodeReferenceDraft::mentionIndex));
        var result = new ArrayList<>(mentions);
        for (var entry : byMention.entrySet()) {
            if (entry.getValue().size() != 1) continue;
            var proposal = entry.getValue().getFirst();
            var source = proposal.mentionIndex();
            var target = proposal.anchorIndex();
            if (!validIndex(valid, source) || !validIndex(valid, target) || byMention.containsKey(target)) continue;

            var reference = mentions.get(source);
            var anchor = mentions.get(target);
            var referenceQuote = locate(reference, proposal.referenceQuote(), byId);
            var anchorQuote = locate(anchor, proposal.anchorQuote(), byId);
            if (referenceQuote == null || anchorQuote == null || anchorQuote.end() > referenceQuote.start()) continue;
            var cited = evidenceSegments(reference);
            if (!cited.contains(anchor.trigger().segmentId()) || !compatible(reference, anchor)) continue;
            if (!uniqueAnchor(mentions, valid, byMention.keySet(), target, reference, referenceQuote, byId, cited))
                continue;
            if (!quotesInheritedFacts(reference, anchor, proposal.anchorQuote())) continue;

            var grounded = inherit(reference, anchor);
            if (valid(grounded, segments)) result.set(source, grounded);
        }
        return List.copyOf(result);
    }

    /** The quoted anchor cannot be preferred over another compatible episode in the same cited context. */
    private static boolean uniqueAnchor(
            List<EventMentionDraft> mentions,
            List<Boolean> valid,
            Set<Integer> references,
            int chosen,
            EventMentionDraft reference,
            Span referenceQuote,
            Map<String, ArticleSegment> segments,
            Set<String> cited) {
        for (int index = 0; index < mentions.size(); index++) {
            if (index == chosen || references.contains(index) || !valid.get(index)) continue;
            var other = mentions.get(index);
            if (other.trigger() != null
                    && cited.contains(other.trigger().segmentId())
                    && segments.get(other.trigger().segmentId()).startOffset() <= referenceQuote.start()
                    && compatible(reference, other)) return false;
        }
        return true;
    }

    private static boolean compatible(EventMentionDraft reference, EventMentionDraft anchor) {
        var label = EventLabelNormalizer.normalize(reference.rawTypeLabel());
        return reference.modality() == anchor.modality()
                && (reference.type() == null || reference.type() == anchor.type())
                && label != null
                && label.equals(EventLabelNormalizer.normalize(anchor.rawTypeLabel()))
                && compatibleTime(reference.time(), anchor.time())
                && compatibleArguments(reference.arguments(), anchor.arguments());
    }

    private static boolean compatibleTime(MentionedTimeDraft reference, MentionedTimeDraft anchor) {
        if (reference.kind() == EventTimeKind.UNKNOWN || anchor.kind() == EventTimeKind.UNKNOWN) return true;
        if (reference.granularity() != anchor.granularity()) return false;
        if (reference.start() == null || anchor.start() == null) {
            return Objects.equals(reference.expression(), anchor.expression());
        }
        return Objects.equals(reference.start(), anchor.start()) && Objects.equals(reference.end(), anchor.end());
    }

    private static boolean compatibleArguments(List<EventArgumentDraft> reference, List<EventArgumentDraft> anchor) {
        var byRole = anchor.stream().collect(Collectors.groupingBy(EpisodeContextGrounding::role));
        for (var argument : reference) {
            var matchingRole = byRole.get(role(argument));
            if (matchingRole != null
                    && matchingRole.stream()
                            .noneMatch(item -> item.value()
                                    .strip()
                                    .equalsIgnoreCase(argument.value().strip()))) return false;
        }
        return true;
    }

    private static boolean quotesInheritedFacts(EventMentionDraft reference, EventMentionDraft anchor, String quote) {
        var presentRoles = reference.arguments().stream()
                .map(EpisodeContextGrounding::role)
                .collect(Collectors.toSet());
        var segment = anchor.trigger().segmentId();
        var supportsArguments = anchor.arguments().stream()
                .filter(item -> !presentRoles.contains(role(item)))
                .allMatch(item -> segment.equals(item.segmentId()) && quote.contains(item.value()));
        var borrowsTime = reference.time().kind() == EventTimeKind.UNKNOWN
                && anchor.time().kind() != EventTimeKind.UNKNOWN;
        return supportsArguments
                && (!borrowsTime
                        || (segment.equals(anchor.time().segmentId())
                                && quote.contains(anchor.time().expression())));
    }

    private static EventMentionDraft inherit(EventMentionDraft reference, EventMentionDraft anchor) {
        var presentRoles = reference.arguments().stream()
                .map(EpisodeContextGrounding::role)
                .collect(Collectors.toSet());
        var arguments = new ArrayList<>(reference.arguments());
        anchor.arguments().stream()
                .filter(item -> !presentRoles.contains(role(item)))
                .forEach(arguments::add);
        var time = reference.time().kind() == EventTimeKind.UNKNOWN ? anchor.time() : reference.time();
        var evidence = new ArrayList<>(reference.evidence());
        var cited = new HashSet<>(evidenceSegments(reference));
        arguments.stream()
                .map(EventArgumentDraft::segmentId)
                .filter(cited::add)
                .map(EvidenceReferenceDraft::new)
                .forEach(evidence::add);
        if (time.segmentId() != null && cited.add(time.segmentId())) {
            evidence.add(new EvidenceReferenceDraft(time.segmentId()));
        }
        return new EventMentionDraft(
                anchor.type(),
                reference.statement(),
                reference.modality(),
                reference.trigger(),
                arguments,
                time,
                evidence,
                reference.rawTypeLabel());
    }

    private static String role(EventArgumentDraft argument) {
        return argument.role() == null
                ? Objects.requireNonNullElse(
                        EventLabelNormalizer.normalize(argument.rawRoleLabel()), argument.rawRoleLabel())
                : argument.role().name();
    }

    private static Set<String> evidenceSegments(EventMentionDraft mention) {
        return mention.evidence().stream()
                .map(EvidenceReferenceDraft::segmentId)
                .collect(Collectors.toSet());
    }

    private boolean valid(EventMentionDraft mention, List<ArticleSegment> segments) {
        try {
            validator.validate(mention, segments);
            return true;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return false;
        }
    }

    private static boolean validIndex(List<Boolean> valid, int index) {
        return index >= 0 && index < valid.size() && valid.get(index);
    }

    private static Span locate(EventMentionDraft mention, String quote, Map<String, ArticleSegment> segments) {
        if (mention.trigger() == null
                || quote == null
                || quote.isBlank()
                || !quote.contains(mention.trigger().text())) {
            return null;
        }
        var segment = segments.get(mention.trigger().segmentId());
        int offset = segment.text().indexOf(quote);
        if (offset < 0 || segment.text().indexOf(quote, offset + 1) >= 0) return null;
        int start = segment.startOffset() + offset;
        return new Span(start, start + quote.length());
    }

    private record Span(int start, int end) {}
}
