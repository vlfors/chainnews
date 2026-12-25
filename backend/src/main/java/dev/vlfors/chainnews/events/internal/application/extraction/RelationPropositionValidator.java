package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * REL-68 trust boundary. A proposition records whether the text presents one mention as an
 * explanation of another. The cue is optional audit text and is not classified. A proposition
 * that is not presented as an explanation is rejected, so pure chronology is not stored.
 * Storing a proposition does not accept a relation.
 */
public final class RelationPropositionValidator {
    public RelationClaimValidator.Outcome validate(
            List<RelationClaimDraft> drafts, Map<Integer, Integer> mentionIndexByDraft, List<ArticleSegment> segments) {
        return validate(drafts, mentionIndexByDraft, segments, List.of());
    }

    public RelationClaimValidator.Outcome validate(
            List<RelationClaimDraft> drafts,
            Map<Integer, Integer> mentionIndexByDraft,
            List<ArticleSegment> segments,
            List<EventMentionDraft> mentionDrafts) {
        Objects.requireNonNull(drafts, "drafts must not be null");
        Objects.requireNonNull(mentionDrafts, "mentionDrafts must not be null");
        var segmentText = new HashMap<String, String>();
        for (var segment : Objects.requireNonNull(segments, "segments must not be null")) {
            segmentText.put(segment.id(), RelationClaimValidator.normalize(segment.text()));
        }
        var accepted = new ArrayList<RelationClaim>();
        var rejected = new ArrayList<RejectedRelationClaim>();
        var seen = new HashSet<RelationClaim>();
        for (var index = 0; index < drafts.size(); index++) {
            var draft = bindAssertedContent(drafts.get(index), mentionDrafts);
            var reason = problem(draft, mentionIndexByDraft, segmentText, mentionDrafts);
            RelationClaim claim = null;
            if (reason == null) {
                claim = toClaim(draft, mentionIndexByDraft);
                if (!seen.add(claim)) reason = "DUPLICATE";
                else if (accepted.size() == RelationClaimValidator.MAX_CLAIMS_PER_ARTICLE) reason = "TOO_MANY_CLAIMS";
            }
            if (reason == null) accepted.add(claim);
            else rejected.add(new RejectedRelationClaim(index, reason));
        }
        return new RelationClaimValidator.Outcome(accepted, rejected);
    }

    /**
     * A speech act and the event it describes remain separate mentions, but the speech act must not
     * replace the asserted causal endpoint. When exactly one nested content mention exists, binding
     * it is a structural identity repair. Multiple possible contents stay ambiguous and are rejected
     * by {@link #problem(RelationClaimDraft, Map, Map, List)} instead of being guessed.
     */
    private static RelationClaimDraft bindAssertedContent(RelationClaimDraft draft, List<EventMentionDraft> mentions) {
        var cause = assertedContent(draft.causeDraftIndex(), mentions);
        var effect = assertedContent(draft.effectDraftIndex(), mentions);
        if (Objects.equals(cause, draft.causeDraftIndex()) && Objects.equals(effect, draft.effectDraftIndex())) {
            return draft;
        }
        return new RelationClaimDraft(
                draft.causeKey(),
                draft.effectKey(),
                cause,
                effect,
                draft.kind(),
                draft.cue(),
                draft.attribution(),
                draft.attributedTo(),
                draft.hedged(),
                draft.negated(),
                draft.mechanism(),
                draft.evidence(),
                draft.authorPresentsAsExplanation(),
                draft.polarity());
    }

    private static Integer assertedContent(Integer endpointIndex, List<EventMentionDraft> mentions) {
        if (endpointIndex == null
                || endpointIndex < 0
                || endpointIndex >= mentions.size()
                || !SpeechActPolicy.isSpeechAct(mentions.get(endpointIndex))) {
            return endpointIndex;
        }
        var nested = new ArrayList<Integer>();
        for (var index = 0; index < mentions.size(); index++) {
            if (index == endpointIndex || SpeechActPolicy.isSpeechAct(mentions.get(index))) continue;
            if (SpeechActPolicy.nestedStatement(
                    mentions.get(endpointIndex).statement(), mentions.get(index).statement())) {
                nested.add(index);
            }
        }
        return nested.size() == 1 ? nested.getFirst() : endpointIndex;
    }

    private static String problem(
            RelationClaimDraft draft,
            Map<Integer, Integer> mentions,
            Map<String, String> segments,
            List<EventMentionDraft> mentionDrafts) {
        if (draft.kind() != null) return "INVALID_KIND";
        if (draft.causeDraftIndex() == null || draft.effectDraftIndex() == null) return "UNKNOWN_MENTION_KEY";
        if (!mentions.containsKey(draft.causeDraftIndex()) || !mentions.containsKey(draft.effectDraftIndex())) {
            return "MENTION_REJECTED";
        }
        if (draft.causeDraftIndex().equals(draft.effectDraftIndex())) return "SELF_CLAIM";
        if (speechActProxy(draft.causeDraftIndex(), mentionDrafts)
                || speechActProxy(draft.effectDraftIndex(), mentionDrafts)) {
            return "SPEECH_ACT_PROXY_ENDPOINT";
        }
        if (!Boolean.TRUE.equals(draft.authorPresentsAsExplanation())) return "NOT_AN_EXPLANATION";
        if (polarity(draft.polarity()) == null) return "INVALID_POLARITY";
        var attribution = attribution(draft.attribution());
        if (attribution == null) return "INVALID_ATTRIBUTION";
        if (attribution == RelationClaim.Attribution.ATTRIBUTED
                && (draft.attributedTo() == null || draft.attributedTo().isBlank())) {
            return "MISSING_ATTRIBUTED_TO";
        }
        if (draft.cue() != null
                && (draft.cue().isBlank() || draft.cue().strip().length() > RelationClaimValidator.MAX_CUE_LENGTH)) {
            return "INVALID_CUE";
        }
        if (draft.hedged() == null || draft.negated() == null) return "MISSING_FLAGS";
        if (draft.mechanism() != null
                && (draft.mechanism().isBlank()
                        || draft.mechanism().strip().length() > RelationClaimValidator.MAX_MECHANISM_LENGTH)) {
            return "INVALID_MECHANISM";
        }
        if (draft.evidence().isEmpty() || draft.evidence().size() > RelationClaimValidator.MAX_EVIDENCE) {
            return "INVALID_EVIDENCE";
        }
        for (var evidence : draft.evidence()) {
            var text = evidence.segmentId() == null ? null : segments.get(evidence.segmentId());
            if (text == null) return "UNKNOWN_SEGMENT";
            if (evidence.quote() == null
                    || evidence.quote().isBlank()
                    || evidence.quote().strip().length() > RelationClaimValidator.MAX_QUOTE_LENGTH) {
                return "INVALID_QUOTE";
            }
            if (!text.contains(RelationClaimValidator.normalize(evidence.quote()))) return "QUOTE_NOT_IN_SEGMENT";
        }
        return null;
    }

    private static boolean speechActProxy(int endpointIndex, List<EventMentionDraft> mentions) {
        if (endpointIndex < 0 || endpointIndex >= mentions.size()) return false;
        var endpoint = mentions.get(endpointIndex);
        if (!SpeechActPolicy.isSpeechAct(endpoint)) return false;
        for (var index = 0; index < mentions.size(); index++) {
            if (index == endpointIndex) continue;
            var content = mentions.get(index);
            if (!SpeechActPolicy.isSpeechAct(content)
                    && SpeechActPolicy.nestedStatement(endpoint.statement(), content.statement())) return true;
        }
        return false;
    }

    private static RelationClaim toClaim(RelationClaimDraft draft, Map<Integer, Integer> mentions) {
        var attribution = attribution(draft.attribution());
        var polarity = polarity(draft.polarity());
        var negated = Boolean.TRUE.equals(draft.negated()) || polarity == RelationClaim.Polarity.DENIES;
        return new RelationClaim(
                mentions.get(draft.causeDraftIndex()),
                mentions.get(draft.effectDraftIndex()),
                null,
                draft.cue() == null ? null : draft.cue().strip(),
                attribution,
                attribution == RelationClaim.Attribution.ATTRIBUTED
                        ? draft.attributedTo().strip()
                        : null,
                draft.hedged(),
                negated,
                draft.mechanism() == null ? null : draft.mechanism().strip(),
                draft.evidence().stream()
                        .map(e -> new RelationClaim.Evidence(
                                e.segmentId(), e.quote().strip()))
                        .toList(),
                RelationClaim.PROPOSITION_CONTRACT,
                true,
                polarity,
                RelationClaim.EXTRACTOR_CONTRACT_V2);
    }

    private static RelationClaim.Polarity polarity(String value) {
        if (value == null) return null;
        for (var constant : RelationClaim.Polarity.values()) {
            if (constant.name().equals(value)) return constant;
        }
        return null;
    }

    private static RelationClaim.Attribution attribution(String value) {
        if (value == null) return null;
        for (var constant : RelationClaim.Attribution.values()) {
            if (constant.name().equals(value)) return constant;
        }
        return null;
    }
}
