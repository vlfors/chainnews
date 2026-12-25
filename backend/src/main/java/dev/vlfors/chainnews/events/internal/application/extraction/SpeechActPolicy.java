package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Shared identity rule for reporting shells and the event content asserted inside them. */
public final class SpeechActPolicy {
    private static final Set<String> STOP = Set.of(
            "a", "an", "the", "at", "by", "for", "from", "in", "of", "on", "to", "and", "as", "that", "it", "its",
            "this", "said", "says");

    private SpeechActPolicy() {}

    public static boolean isSpeechAct(EventMentionDraft mention) {
        return isSpeechAct(mention.type() == null ? null : mention.type().name(), mention.rawTypeLabel());
    }

    public static boolean isSpeechAct(String canonicalType, String rawTypeLabel) {
        if (EventType.PUBLIC_STATEMENT.name().equals(canonicalType)) return true;
        var label = rawTypeLabel == null ? "" : rawTypeLabel.toUpperCase(Locale.ROOT);
        return label.contains("STATEMENT")
                || label.contains("ANNOUNCEMENT")
                || label.contains("REPORT")
                || label.contains("COMMENT")
                || label.contains("REMARK");
    }

    public static boolean nestedStatement(String speechStatement, String contentStatement) {
        if (speechStatement == null || contentStatement == null) return false;
        var speech = RelationClaimValidator.normalize(speechStatement).toLowerCase(Locale.ROOT);
        var content = RelationClaimValidator.normalize(contentStatement).toLowerCase(Locale.ROOT);
        if (content.length() >= 8 && speech.contains(content)) return true;
        var contentTokens = tokens(content);
        if (contentTokens.size() < 2) return false;
        var speechTokens = tokens(speech);
        var matched = contentTokens.stream().filter(speechTokens::contains).count();
        return matched * 4 >= contentTokens.size() * 3;
    }

    private static Set<String> tokens(String value) {
        var result = new HashSet<String>();
        for (var token : value.split("[^\\p{L}\\p{N}]+")) {
            if (token.length() > 1 && !STOP.contains(token)) result.add(token);
        }
        return Set.copyOf(result);
    }
}
