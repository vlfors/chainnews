package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.resolution.EventTypeResolutionPolicy;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Checks an extracted mention against the identity roles that automatic
 * resolution will later require.
 *
 * <p>Only draft arguments are inspected. Cardinality is measured by distinct
 * normalized source values, so blank values and repeats of one name never
 * satisfy a multi-party requirement.</p>
 */
public final class RequiredIdentityRoleCompletenessChecker {

    private final EventTypeResolutionPolicy resolutionPolicy;

    public RequiredIdentityRoleCompletenessChecker() {
        this(new EventTypeResolutionPolicy());
    }

    RequiredIdentityRoleCompletenessChecker(EventTypeResolutionPolicy resolutionPolicy) {
        this.resolutionPolicy = Objects.requireNonNull(resolutionPolicy, "resolutionPolicy must not be null");
    }

    public RequiredRoleCompleteness check(EventMentionDraft draft) {
        Objects.requireNonNull(draft, "draft must not be null");
        if (draft.type() == null) {
            return RequiredRoleCompleteness.COMPLETE;
        }
        var requirement = resolutionPolicy.requirementFor(draft.type());
        if (requirement.isEmpty()) {
            return RequiredRoleCompleteness.COMPLETE;
        }
        var distinctValues = distinctValuesByRole(draft);

        var missingAllOf = EnumSet.noneOf(EventArgumentRole.class);
        var insufficient = new EnumMap<EventArgumentRole, Integer>(EventArgumentRole.class);
        for (var role : requirement.get().allOf()) {
            var count = distinctValues.getOrDefault(role, Set.of()).size();
            if (count == 0) {
                missingAllOf.add(role);
            }
            var minimum = requirement.get().minimumDistinctIds(role);
            if (minimum > 1 && count < minimum) {
                insufficient.put(role, minimum);
            }
        }

        var missingAnyOf = EnumSet.noneOf(EventArgumentRole.class);
        var anyOf = requirement.get().anyOf();
        if (!anyOf.isEmpty() && anyOf.stream().noneMatch(distinctValues::containsKey)) {
            missingAnyOf.addAll(anyOf);
        }
        return new RequiredRoleCompleteness(missingAllOf, missingAnyOf, insufficient);
    }

    static String normalize(String value) {
        return value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static Map<EventArgumentRole, Set<String>> distinctValuesByRole(EventMentionDraft draft) {
        var result = new EnumMap<EventArgumentRole, Set<String>>(EventArgumentRole.class);
        if (draft.arguments() == null) {
            return result;
        }
        for (var argument : draft.arguments()) {
            if (argument == null
                    || argument.role() == null
                    || argument.value() == null
                    || argument.value().isBlank()) {
                continue;
            }
            result.computeIfAbsent(argument.role(), ignored -> new HashSet<>()).add(normalize(argument.value()));
        }
        return result;
    }
}
