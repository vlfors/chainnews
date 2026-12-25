package dev.vlfors.chainnews.events.internal.application.resolution.retrieval;

import dev.vlfors.chainnews.events.internal.application.classification.EventLabelNormalizer;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Narrow lexical families used only to discover candidates while both mentions
 * are still unclassified. A family is a retrieval hint, never a classification
 * or merge decision.
 */
public enum UnclassifiedEventTypeFamily {
    MARKET_MOVEMENT(
            Pattern.compile("(^|_).*PRICE_(INCREASE|RISE|RALLY|JUMP|GAIN|CLIMB|DECLINE|DROP|FALL|SLIDE|PLUNGE)$")),
    PRODUCTION_CHANGE(Pattern.compile(
            "(^|_).*(PRODUCTION|OUTPUT|SUPPLY)_(CUT|REDUCTION|REMOVAL|HALT|SUSPENSION)(_ANNOUNCEMENT)?$")),
    FACILITY_CLOSURE(Pattern.compile("(^|_).*(FACILITY|BERTH|PORT)_(CLOSURE|CLOSING|SHUTDOWN)$")),
    EXPORT_RULE_CHANGE(Pattern.compile("(^|_).*(CHIP_)?EXPORT_(RULE|RULES)_(CHANGE|TIGHTENING|RESTRICTION)$"));

    private final Pattern labelPattern;

    UnclassifiedEventTypeFamily(Pattern labelPattern) {
        this.labelPattern = labelPattern;
    }

    public static Optional<UnclassifiedEventTypeFamily> fromRawLabel(String rawLabel) {
        var normalized = EventLabelNormalizer.normalize(rawLabel);
        if (normalized == null) return Optional.empty();
        for (var family : values()) {
            if (family.labelPattern.matcher(normalized).matches()) return Optional.of(family);
        }
        return Optional.empty();
    }
}
