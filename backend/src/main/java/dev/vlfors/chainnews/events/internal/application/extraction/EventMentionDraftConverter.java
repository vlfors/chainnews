package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Converts untrusted extractor output into a verified, article-bound mention.
 */
public final class EventMentionDraftConverter {

    private final EventMentionValidator validator;

    public EventMentionDraftConverter(EventMentionValidator validator) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
    }

    public EventMention convert(ArticleForExtraction article, List<ArticleSegment> segments, EventMentionDraft draft) {
        Objects.requireNonNull(article, "article must not be null");
        validator.validate(draft, segments);

        var segmentsById = indexAnchoredSegments(article, segments);
        var evidenceById = createEvidence(article, draft, segmentsById);
        var evidence = draft.evidence().stream()
                .map(reference -> evidenceById.get(reference.segmentId()))
                .toList();
        var trigger = convertTrigger(draft.trigger(), evidenceById);
        var arguments = draft.arguments().stream()
                .map(argument -> convertArgument(argument, evidenceById))
                .toList();
        var time = convertTime(draft.time(), evidenceById);

        return new EventMention(
                article.articleId(),
                article.contentHash(),
                draft.type(),
                draft.statement(),
                draft.modality(),
                trigger,
                arguments,
                time,
                evidence,
                draft.rawTypeLabel());
    }

    /**
     * Checks the article-level part of {@link #convert}: segments come from
     * the deterministic segmenter, so a failure here is a defect, not an
     * invalid extractor draft.
     */
    public void verifySegments(ArticleForExtraction article, List<ArticleSegment> segments) {
        Objects.requireNonNull(article, "article must not be null");
        indexAnchoredSegments(article, segments);
    }

    private static Map<String, ArticleSegment> indexAnchoredSegments(
            ArticleForExtraction article, List<ArticleSegment> segments) {
        Objects.requireNonNull(segments, "segments must not be null");
        var result = new LinkedHashMap<String, ArticleSegment>();
        for (var segment : segments) {
            Objects.requireNonNull(segment, "segment must not be null");
            requireAnchored(article.content(), segment);
            var previous = result.put(segment.id(), segment);
            if (previous != null) {
                throw new IllegalArgumentException("segments contain duplicate id: " + segment.id());
            }
        }
        return Map.copyOf(result);
    }

    private static void requireAnchored(String content, ArticleSegment segment) {
        if (segment.endOffset() > content.length()) {
            throw new IllegalArgumentException("segment " + segment.id() + " exceeds article content");
        }
        var sourceText = content.substring(segment.startOffset(), segment.endOffset());
        if (!sourceText.equals(segment.text())) {
            throw new IllegalArgumentException(
                    "segment " + segment.id() + " does not match article content at its offsets");
        }
    }

    private static Map<String, EvidenceReference> createEvidence(
            ArticleForExtraction article, EventMentionDraft draft, Map<String, ArticleSegment> segmentsById) {
        var result = new LinkedHashMap<String, EvidenceReference>();
        for (var draftReference : draft.evidence()) {
            var segment = segmentsById.get(draftReference.segmentId());
            result.put(
                    segment.id(),
                    new EvidenceReference(
                            article.articleId(),
                            article.contentHash(),
                            segment.startOffset(),
                            segment.endOffset(),
                            segment.text()));
        }
        return Map.copyOf(result);
    }

    private static EventTrigger convertTrigger(TriggerDraft trigger, Map<String, EvidenceReference> evidenceById) {
        if (trigger == null) {
            return null;
        }
        return new EventTrigger(trigger.text(), evidenceById.get(trigger.segmentId()));
    }

    private static EventArgument convertArgument(
            EventArgumentDraft argument, Map<String, EvidenceReference> evidenceById) {
        return new EventArgument(
                argument.role(), argument.value(), evidenceById.get(argument.segmentId()), argument.rawRoleLabel());
    }

    private static MentionedTime convertTime(MentionedTimeDraft time, Map<String, EvidenceReference> evidenceById) {
        if (time.kind() == EventTimeKind.UNKNOWN) {
            return MentionedTime.unknown();
        }
        return new MentionedTime(
                time.expression(),
                time.kind(),
                time.granularity(),
                time.start(),
                time.end(),
                evidenceById.get(time.segmentId()));
    }
}
