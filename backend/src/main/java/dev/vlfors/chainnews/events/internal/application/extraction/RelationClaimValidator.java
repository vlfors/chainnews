package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Trust boundary for relation claims (stage-6 spec 6.3). Each claim is checked on its own: an invalid
 * claim is rejected with a reason code and never affects the mentions or the other claims.
 */
public final class RelationClaimValidator {

    public static final int MAX_CLAIMS_PER_ARTICLE = 10;
    static final int MAX_QUOTE_LENGTH = 400;
    static final int MAX_EVIDENCE = 5;
    static final int MAX_CUE_LENGTH = 100;
    static final int MAX_MECHANISM_LENGTH = 500;
    static final int MAX_ATTRIBUTED_TO_LENGTH = 200;

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public record Outcome(List<RelationClaim> claims, List<RejectedRelationClaim> rejected) {
        public Outcome {
            claims = List.copyOf(claims);
            rejected = List.copyOf(rejected);
        }
    }

    /**
     * @param drafts              claim drafts in extractor order
     * @param mentionIndexByDraft draft index to the index of the accepted mention; rejected drafts are absent
     * @param segments            the segments the extractor was given
     */
    public Outcome validate(
            List<RelationClaimDraft> drafts, Map<Integer, Integer> mentionIndexByDraft, List<ArticleSegment> segments) {
        Objects.requireNonNull(drafts, "drafts must not be null");
        Objects.requireNonNull(mentionIndexByDraft, "mentionIndexByDraft must not be null");
        var segmentText = new HashMap<String, String>();
        for (var segment : Objects.requireNonNull(segments, "segments must not be null")) {
            segmentText.put(segment.id(), normalize(segment.text()));
        }
        var accepted = new ArrayList<RelationClaim>();
        var rejected = new ArrayList<RejectedRelationClaim>();
        var seen = new HashSet<String>();
        for (var index = 0; index < drafts.size(); index++) {
            var draft = drafts.get(index);
            var reason = problem(draft, mentionIndexByDraft, segmentText);
            RelationClaim claim = null;
            if (reason == null) {
                claim = toClaim(draft, mentionIndexByDraft);
                if (!seen.add(claim.causeMentionIndex() + ">" + claim.effectMentionIndex() + ":" + claim.kind())) {
                    reason = "DUPLICATE";
                } else if (accepted.size() == MAX_CLAIMS_PER_ARTICLE) {
                    reason = "TOO_MANY_CLAIMS";
                }
            }
            if (reason == null) {
                accepted.add(claim);
            } else {
                rejected.add(new RejectedRelationClaim(index, reason));
            }
        }
        return new Outcome(accepted, rejected);
    }

    private static String problem(
            RelationClaimDraft draft, Map<Integer, Integer> mentionIndexByDraft, Map<String, String> segmentText) {
        if (draft.causeDraftIndex() == null || draft.effectDraftIndex() == null) {
            return "UNKNOWN_MENTION_KEY";
        }
        if (!mentionIndexByDraft.containsKey(draft.causeDraftIndex())
                || !mentionIndexByDraft.containsKey(draft.effectDraftIndex())) {
            return "MENTION_REJECTED";
        }
        if (draft.causeDraftIndex().equals(draft.effectDraftIndex())) {
            return "SELF_CLAIM";
        }
        if (parse(RelationClaim.Kind.class, draft.kind()) == null) {
            return "INVALID_KIND";
        }
        var attribution = parse(RelationClaim.Attribution.class, draft.attribution());
        if (attribution == null) {
            return "INVALID_ATTRIBUTION";
        }
        if (attribution == RelationClaim.Attribution.ATTRIBUTED
                && !isText(draft.attributedTo(), MAX_ATTRIBUTED_TO_LENGTH)) {
            return "MISSING_ATTRIBUTED_TO";
        }
        if (!isText(draft.cue(), MAX_CUE_LENGTH)) {
            return "INVALID_CUE";
        }
        if (draft.hedged() == null || draft.negated() == null) {
            return "MISSING_FLAGS";
        }
        if (draft.mechanism() != null && !isText(draft.mechanism(), MAX_MECHANISM_LENGTH)) {
            return "INVALID_MECHANISM";
        }
        if (draft.evidence().isEmpty() || draft.evidence().size() > MAX_EVIDENCE) {
            return "INVALID_EVIDENCE";
        }
        for (var evidence : draft.evidence()) {
            var text = evidence.segmentId() == null ? null : segmentText.get(evidence.segmentId());
            if (text == null) {
                return "UNKNOWN_SEGMENT";
            }
            if (!isText(evidence.quote(), MAX_QUOTE_LENGTH)) {
                return "INVALID_QUOTE";
            }
            if (!text.contains(normalize(evidence.quote()))) {
                return "QUOTE_NOT_IN_SEGMENT";
            }
        }
        return null;
    }

    private static RelationClaim toClaim(RelationClaimDraft draft, Map<Integer, Integer> mentionIndexByDraft) {
        var attribution = parse(RelationClaim.Attribution.class, draft.attribution());
        return new RelationClaim(
                mentionIndexByDraft.get(draft.causeDraftIndex()),
                mentionIndexByDraft.get(draft.effectDraftIndex()),
                parse(RelationClaim.Kind.class, draft.kind()),
                draft.cue().strip(),
                attribution,
                attribution == RelationClaim.Attribution.ATTRIBUTED
                        ? draft.attributedTo().strip()
                        : null,
                draft.hedged(),
                draft.negated(),
                draft.mechanism() == null ? null : draft.mechanism().strip(),
                draft.evidence().stream()
                        .map(e -> new RelationClaim.Evidence(
                                e.segmentId(), e.quote().strip()))
                        .toList());
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (var constant : type.getEnumConstants()) {
            if (constant.name().equals(value)) {
                return constant;
            }
        }
        return null;
    }

    private static boolean isText(String value, int maxLength) {
        return value != null && !value.isBlank() && value.strip().length() <= maxLength;
    }

    /** Collapses whitespace and unifies typographic quotes so a faithful quote is not rejected over them. */
    static String normalize(String text) {
        var unified =
                text.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"');
        return WHITESPACE.matcher(unified).replaceAll(" ").strip();
    }
}
