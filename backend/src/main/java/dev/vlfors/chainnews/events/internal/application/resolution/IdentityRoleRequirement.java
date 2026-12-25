package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Minimum participant-role evidence required before automatic event
 * resolution may attach a mention.
 *
 * <p>Every role in {@code allOf} must be present. When {@code anyOf} is not
 * empty, at least one role from that set must also be present. Selected
 * {@code allOf} roles may additionally require multiple distinct canonical
 * entity IDs.</p>
 */
public record IdentityRoleRequirement(
        Set<EventArgumentRole> allOf,
        Set<EventArgumentRole> anyOf,
        Map<EventArgumentRole, Integer> minimumDistinctIdsByRole) {

    public IdentityRoleRequirement(Set<EventArgumentRole> allOf, Set<EventArgumentRole> anyOf) {
        this(allOf, anyOf, Map.of());
    }

    public IdentityRoleRequirement {
        allOf = immutableRoles(allOf, "allOf");
        anyOf = immutableRoles(anyOf, "anyOf");
        minimumDistinctIdsByRole = immutableCardinalities(minimumDistinctIdsByRole, allOf);
        if (allOf.isEmpty() && anyOf.isEmpty()) {
            throw new IllegalArgumentException("at least one identity-role requirement is required");
        }

        var overlap = EnumSet.noneOf(EventArgumentRole.class);
        overlap.addAll(allOf);
        overlap.retainAll(anyOf);
        if (!overlap.isEmpty()) {
            throw new IllegalArgumentException("allOf and anyOf must not overlap: " + overlap);
        }
    }

    public int minimumDistinctIds(EventArgumentRole role) {
        Objects.requireNonNull(role, "role must not be null");
        return minimumDistinctIdsByRole.getOrDefault(role, 1);
    }

    public IdentityRoleEvaluation evaluate(Collection<EventArgumentRole> presentRoles) {
        var present = mutableRoles(presentRoles, "presentRoles");

        var missingAllOf = EnumSet.noneOf(EventArgumentRole.class);
        missingAllOf.addAll(allOf);
        missingAllOf.removeAll(present);

        var unsatisfiedAnyOf = EnumSet.noneOf(EventArgumentRole.class);
        if (!anyOf.isEmpty() && present.stream().noneMatch(anyOf::contains)) {
            unsatisfiedAnyOf.addAll(anyOf);
        }

        var result = missingAllOf.isEmpty() && unsatisfiedAnyOf.isEmpty()
                ? ResolutionCheckResult.PASS
                : ResolutionCheckResult.UNKNOWN;
        return new IdentityRoleEvaluation(result, missingAllOf, unsatisfiedAnyOf);
    }

    private static Set<EventArgumentRole> immutableRoles(Collection<EventArgumentRole> roles, String name) {
        return Set.copyOf(mutableRoles(roles, name));
    }

    private static EnumSet<EventArgumentRole> mutableRoles(Collection<EventArgumentRole> roles, String name) {
        Objects.requireNonNull(roles, name + " must not be null");
        var copy = EnumSet.noneOf(EventArgumentRole.class);
        for (var role : roles) {
            copy.add(Objects.requireNonNull(role, name + " must not contain null"));
        }
        return copy;
    }

    private static Map<EventArgumentRole, Integer> immutableCardinalities(
            Map<EventArgumentRole, Integer> cardinalities, Set<EventArgumentRole> allOf) {
        Objects.requireNonNull(cardinalities, "minimumDistinctIdsByRole must not be null");
        for (var entry : cardinalities.entrySet()) {
            var role = Objects.requireNonNull(entry.getKey(), "minimumDistinctIdsByRole must not contain a null role");
            var minimum = Objects.requireNonNull(
                    entry.getValue(), "minimumDistinctIdsByRole must not contain a null minimum");
            if (!allOf.contains(role)) {
                throw new IllegalArgumentException("cardinality role must belong to allOf: " + role);
            }
            if (minimum < 2) {
                throw new IllegalArgumentException("explicit minimumDistinctIds must be at least 2");
            }
        }
        return Map.copyOf(cardinalities);
    }
}
