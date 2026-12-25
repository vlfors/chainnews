package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Deterministic check that a stored relation claim names the right event as its cause (stage 6,
 * side binding). A claim that fails it does not reach causal analysis: its Event-level link is
 * deferred. Only a hard, text-free signal is checked; whether the quote names the bound mention is
 * left to the models, since articles routinely refer to an event of a neighbouring sentence.
 */
public final class RelationClaimSideCheck {

    /**
     * The claim is reported by a named source, and the bound cause is that source's own statement:
     * the speaker explains the cause, the statement is not the cause.
     */
    public static final String REPORTER_AS_CAUSE = "REPORTER_AS_CAUSE";

    private RelationClaimSideCheck() {}

    /**
     * @param attribution         stored claim attribution: AUTHOR or ATTRIBUTED
     * @param attributedTo        the named source of an ATTRIBUTED claim, otherwise {@code null}
     * @param causeEventType      event type of the claim's cause mention
     * @param causeArgumentValues argument values of the claim's cause mention
     * @return the deferral reason, empty when the claim may be used
     */
    public static Optional<String> deferralReason(
            String attribution, String attributedTo, String causeEventType, Collection<String> causeArgumentValues) {
        Objects.requireNonNull(causeArgumentValues, "causeArgumentValues must not be null");
        if (!RelationClaim.Attribution.ATTRIBUTED.name().equals(attribution)
                || attributedTo == null
                || !EventType.PUBLIC_STATEMENT.name().equals(causeEventType)) {
            return Optional.empty();
        }
        var source = key(attributedTo);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        for (var value : causeArgumentValues) {
            var argument = value == null ? "" : key(value);
            if (!argument.isEmpty() && (containsWords(source, argument) || containsWords(argument, source))) {
                return Optional.of(REPORTER_AS_CAUSE);
            }
        }
        return Optional.empty();
    }

    private static String key(String text) {
        return RelationClaimValidator.normalize(text).toLowerCase(Locale.ROOT);
    }

    /** Whole-word containment, so "US" does not match "USDC" while "Wells Fargo" matches "Wells Fargo traders". */
    private static boolean containsWords(String text, String words) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(words) + "(?![\\p{L}\\p{N}])")
                .matcher(text)
                .find();
    }
}
