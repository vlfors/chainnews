package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;

import java.util.Objects;
import java.util.Set;

/**
 * Explains whether a mention has enough participant roles for automatic
 * resolution of one supported event type.
 *
 * <p>Missing roles produce {@link ResolutionCheckResult#UNKNOWN}, not
 * {@code FAIL}. A hard participant conflict can only be established later by
 * comparing resolved entity identifiers.</p>
 */
public record IdentityRoleEvaluation(
        ResolutionCheckResult result, Set<EventArgumentRole> missingAllOf, Set<EventArgumentRole> unsatisfiedAnyOf) {

    public IdentityRoleEvaluation {
        Objects.requireNonNull(result, "result must not be null");
        missingAllOf = Set.copyOf(Objects.requireNonNull(missingAllOf, "missingAllOf must not be null"));
        unsatisfiedAnyOf = Set.copyOf(Objects.requireNonNull(unsatisfiedAnyOf, "unsatisfiedAnyOf must not be null"));

        var requirementsSatisfied = missingAllOf.isEmpty() && unsatisfiedAnyOf.isEmpty();
        if (requirementsSatisfied && result != ResolutionCheckResult.PASS) {
            throw new IllegalArgumentException("satisfied identity-role requirements must be PASS");
        }
        if (!requirementsSatisfied && result != ResolutionCheckResult.UNKNOWN) {
            throw new IllegalArgumentException("missing identity roles must be UNKNOWN");
        }
    }
}
