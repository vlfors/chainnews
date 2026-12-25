package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Requests one bounded second proposition pass only when a causal-looking title names at least two
 * extracted endpoints but the first pass did not connect any such pair. It never creates a claim.
 */
public final class PropositionCompletenessPolicy {
    private static final Set<String> STOP =
            Set.of("a", "an", "the", "of", "to", "in", "for", "and", "at", "by", "from", "its", "it", "with");

    private PropositionCompletenessPolicy() {}

    public static boolean needsRepair(
            ArticleForExtraction article, List<EventMentionDraft> mentions, List<RelationClaimDraft> decodedClaims) {
        var title = titleStructure(article.title());
        if (title == null) return false;
        var before = matchingEndpoints(mentions, title.before());
        var after = matchingEndpoints(mentions, title.after());
        var causes = title.direction() == Direction.CAUSE_AFTER ? after : before;
        var effects = title.direction() == Direction.CAUSE_AFTER ? before : after;
        if (causes.isEmpty() || effects.isEmpty()) return false;
        var endpoints = new HashSet<>(causes);
        endpoints.addAll(effects);
        if (endpoints.size() < 2) return false;
        return decodedClaims.stream()
                .noneMatch(claim -> Boolean.TRUE.equals(claim.authorPresentsAsExplanation())
                        && "SUPPORTS".equals(claim.polarity())
                        && !Boolean.TRUE.equals(claim.negated())
                        && claim.causeDraftIndex() != null
                        && claim.effectDraftIndex() != null
                        && causes.contains(claim.causeDraftIndex())
                        && effects.contains(claim.effectDraftIndex()));
    }

    /**
     * Production trust-boundary variant. Only claims which crossed validation may suppress the bounded retry.
     */
    public static boolean needsRepairFromAccepted(
            ArticleForExtraction article,
            List<EventMentionDraft> mentions,
            Map<Integer, Integer> mentionIndexByDraft,
            List<RelationClaim> acceptedClaims) {
        var title = titleStructure(article.title());
        if (title == null) return false;
        var causeDrafts = matchingEndpoints(
                mentions, title.direction() == Direction.CAUSE_AFTER ? title.after() : title.before());
        var effectDrafts = matchingEndpoints(
                mentions, title.direction() == Direction.CAUSE_AFTER ? title.before() : title.after());
        var causes = acceptedMentionIndexes(causeDrafts, mentionIndexByDraft);
        var effects = acceptedMentionIndexes(effectDrafts, mentionIndexByDraft);
        if (causes.isEmpty() || effects.isEmpty()) return false;
        var endpoints = new HashSet<>(causes);
        endpoints.addAll(effects);
        if (endpoints.size() < 2) return false;
        return acceptedClaims.stream()
                .noneMatch(claim -> claim.positiveProposition()
                        && causes.contains(claim.causeMentionIndex())
                        && effects.contains(claim.effectMentionIndex()));
    }

    private static Set<Integer> acceptedMentionIndexes(
            Set<Integer> draftIndexes, Map<Integer, Integer> mentionIndexByDraft) {
        var result = new HashSet<Integer>();
        draftIndexes.forEach(index -> {
            var mentionIndex = mentionIndexByDraft.get(index);
            if (mentionIndex != null) result.add(mentionIndex);
        });
        return Set.copyOf(result);
    }

    private static Set<Integer> matchingEndpoints(List<EventMentionDraft> mentions, Set<String> titlePart) {
        var result = new HashSet<Integer>();
        for (var index = 0; index < mentions.size(); index++) {
            if (SpeechActPolicy.isSpeechAct(mentions.get(index))) continue;
            var mentionTokens = tokens(mentions.get(index).statement());
            if (oppositeDirection(titlePart, mentionTokens)) continue;
            var shared = new HashSet<>(mentionTokens);
            shared.retainAll(titlePart);
            // A compact title side such as "after approval" can legitimately identify the
            // more specific mention "regulatory approval". Requiring two shared tokens made
            // that endpoint invisible and suppressed the bounded completeness pass. Keep the
            // stronger two-token rule whenever both sides provide enough material.
            var required = Math.min(2, Math.min(mentionTokens.size(), titlePart.size()));
            if (required > 0 && shared.size() >= required) result.add(index);
        }
        return Set.copyOf(result);
    }

    private static boolean oppositeDirection(Set<String> titlePart, Set<String> mentionTokens) {
        return titlePart.contains("movement-up") && mentionTokens.contains("movement-down")
                || titlePart.contains("movement-down") && mentionTokens.contains("movement-up");
    }

    private static TitleStructure titleStructure(String title) {
        var words = words(title);
        for (var index = 0; index < words.size(); index++) {
            var direction = switch (words.get(index)) {
                case "after", "because", "as", "due", "driven" -> Direction.CAUSE_AFTER;
                case "drives", "spurs", "sparks", "pushes" -> Direction.CAUSE_BEFORE;
                default -> null;
            };
            if (direction == null) continue;
            var before = tokens(String.join(" ", words.subList(0, index)));
            var after = tokens(String.join(" ", words.subList(index + 1, words.size())));
            if (!before.isEmpty() && !after.isEmpty()) return new TitleStructure(before, after, direction);
        }
        return null;
    }

    private static Set<String> tokens(String value) {
        var result = new HashSet<String>();
        for (var raw : words(value)) {
            if (raw.isBlank() || STOP.contains(raw)) continue;
            result.add(direction(raw));
        }
        return Set.copyOf(result);
    }

    private static List<String> words(String value) {
        return List.of(value.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"));
    }

    private static String direction(String value) {
        if (Set.of(
                        "rise", "rises", "rose", "rising", "jump", "jumps", "jumped", "spike", "spikes", "spiked",
                        "gain", "gains", "gained", "climb", "climbs", "climbed", "surge", "surges", "surged", "higher",
                        "raise", "raises", "raised")
                .contains(value)) return "movement-up";
        if (Set.of(
                        "fall",
                        "falls",
                        "fell",
                        "falling",
                        "drop",
                        "drops",
                        "dropped",
                        "decline",
                        "declines",
                        "declined",
                        "slide",
                        "slides",
                        "slid",
                        "slip",
                        "slips",
                        "slipped",
                        "lower",
                        "lowered",
                        "lowering")
                .contains(value)) {
            return "movement-down";
        }
        return value;
    }

    private enum Direction {
        CAUSE_BEFORE,
        CAUSE_AFTER
    }

    private record TitleStructure(Set<String> before, Set<String> after, Direction direction) {}
}
