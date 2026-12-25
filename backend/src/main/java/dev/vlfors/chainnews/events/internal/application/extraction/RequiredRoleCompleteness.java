package dev.vlfors.chainnews.events.internal.application.extraction;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Identity-role gaps of one extracted mention against the resolution policy.
 *
 * <p>{@code insufficientCardinality} maps a role to the minimum number of
 * distinct source values the policy requires for it. Collections keep enum
 * order so stored diagnostics are deterministic.</p>
 */
public record RequiredRoleCompleteness(
        Set<EventArgumentRole> missingAllOf,
        Set<EventArgumentRole> missingAnyOf,
        Map<EventArgumentRole, Integer> insufficientCardinality) {

    public static final RequiredRoleCompleteness COMPLETE = new RequiredRoleCompleteness(Set.of(), Set.of(), Map.of());

    public RequiredRoleCompleteness {
        missingAllOf = roles(missingAllOf, "missingAllOf");
        missingAnyOf = roles(missingAnyOf, "missingAnyOf");
        Objects.requireNonNull(insufficientCardinality, "insufficientCardinality must not be null");
        var cardinality = new EnumMap<EventArgumentRole, Integer>(EventArgumentRole.class);
        insufficientCardinality.forEach((role, minimum) -> {
            Objects.requireNonNull(role, "cardinality role must not be null");
            if (minimum == null || minimum < 2) {
                throw new IllegalArgumentException("cardinality minimum must be at least 2");
            }
            cardinality.put(role, minimum);
        });
        insufficientCardinality = Collections.unmodifiableMap(cardinality);
    }

    public boolean complete() {
        return missingAllOf.isEmpty() && missingAnyOf.isEmpty() && insufficientCardinality.isEmpty();
    }

    /** Roles a repair may add to close at least one gap. */
    public Set<EventArgumentRole> requestedRoles() {
        var result = EnumSet.noneOf(EventArgumentRole.class);
        result.addAll(missingAllOf);
        result.addAll(missingAnyOf);
        result.addAll(insufficientCardinality.keySet());
        return Collections.unmodifiableSet(result);
    }

    private static Set<EventArgumentRole> roles(Collection<EventArgumentRole> roles, String name) {
        Objects.requireNonNull(roles, name + " must not be null");
        var result = EnumSet.noneOf(EventArgumentRole.class);
        for (var role : roles) {
            result.add(Objects.requireNonNull(role, name + " must not contain null"));
        }
        return Collections.unmodifiableSet(result);
    }
}
