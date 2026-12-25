package dev.vlfors.chainnews.events.internal.application.resolution;

import dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole;
import dev.vlfors.chainnews.events.internal.application.extraction.EventType;
import dev.vlfors.chainnews.events.internal.application.extraction.EventTypeRolePolicy;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.AUTHORITY;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.BUYER;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.FACILITY;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.LOCATION;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.OPERATOR;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ORGANIZATION;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.SUBJECT;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.TARGET;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.VEHICLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventTypeResolutionPolicyTest {

    private final EventTypeResolutionPolicy policy = new EventTypeResolutionPolicy();

    @Test
    void supportsEveryEventTypeInTheOntology() {
        assertThat(policy.supportedTypes()).containsExactlyInAnyOrderElementsOf(EnumSet.allOf(EventType.class));
    }

    @Test
    void requiresEveryAllOfRoleBeforeAutomaticResolution() {
        var evaluation = policy.evaluate(EventType.ACQUISITION, List.of(TARGET)).orElseThrow();

        assertThat(evaluation.result()).isEqualTo(ResolutionCheckResult.UNKNOWN);
        assertThat(evaluation.missingAllOf()).containsExactly(BUYER);
        assertThat(evaluation.unsatisfiedAnyOf()).isEmpty();
    }

    @Test
    void passesWhenEveryAllOfRoleIsPresent() {
        var evaluation =
                policy.evaluate(EventType.ACQUISITION, List.of(TARGET, BUYER)).orElseThrow();

        assertThat(evaluation.result()).isEqualTo(ResolutionCheckResult.PASS);
        assertThat(evaluation.missingAllOf()).isEmpty();
        assertThat(evaluation.unsatisfiedAnyOf()).isEmpty();
    }

    @Test
    void acceptsOneRoleFromAnAnyOfRequirement() {
        var evaluation =
                policy.evaluate(EventType.DATA_BREACH, List.of(OPERATOR)).orElseThrow();

        assertThat(evaluation.result()).isEqualTo(ResolutionCheckResult.PASS);
    }

    @Test
    void legalProceedingNeedsOnlyOneNamedSideOrTheCourt() {
        assertThat(EventTypeResolutionPolicy.VERSION).isEqualTo("event-type-resolution-policy-v5");
        for (var roles : List.of(
                List.of(AUTHORITY),
                List.of(EventArgumentRole.AFFECTED_PARTY),
                List.of(EventArgumentRole.PLAINTIFF, EventArgumentRole.DEFENDANT))) {
            assertThat(policy.evaluate(EventType.LEGAL_PROCEEDING, roles)
                            .orElseThrow()
                            .result())
                    .as("roles %s", roles)
                    .isEqualTo(ResolutionCheckResult.PASS);
        }
        assertThat(policy.evaluate(EventType.LEGAL_PROCEEDING, List.of())
                        .orElseThrow()
                        .result())
                .isEqualTo(ResolutionCheckResult.UNKNOWN);
    }

    @Test
    void explainsAnUnsatisfiedAnyOfRequirement() {
        var evaluation = policy.evaluate(EventType.ACCIDENT, List.of(LOCATION)).orElseThrow();

        assertThat(evaluation.result()).isEqualTo(ResolutionCheckResult.UNKNOWN);
        assertThat(evaluation.unsatisfiedAnyOf()).containsExactlyInAnyOrder(VEHICLE, FACILITY);
    }

    @Test
    void requiresTwoDistinctOrganizationsForPartnershipAndMerger() {
        for (var type : List.of(EventType.MERGER, EventType.PARTNERSHIP)) {
            var requirement = policy.requirementFor(type).orElseThrow();

            assertThat(requirement.allOf()).containsExactly(ORGANIZATION);
            assertThat(requirement.minimumDistinctIds(ORGANIZATION)).isEqualTo(2);
        }
    }

    @Test
    void usesOnlyRolesAllowedByTheExtractionContract() {
        var extractionPolicy = new EventTypeRolePolicy();

        for (var type : policy.supportedTypes()) {
            var requirement = policy.requirementFor(type).orElseThrow();
            assertThat(extractionPolicy.allowedRoles(type))
                    .containsAll(requirement.allOf())
                    .containsAll(requirement.anyOf());
        }
    }

    @Test
    void exposesImmutableRequirementsAndSupportedTypes() {
        var requirement =
                policy.requirementFor(EventType.REGULATORY_INVESTIGATION).orElseThrow();

        assertThat(requirement.allOf()).containsExactlyInAnyOrder(AUTHORITY, SUBJECT);
        assertThatThrownBy(() -> requirement.allOf().add(TARGET)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> policy.supportedTypes().add(EventType.MERGER))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsAnEmptyOrOverlappingRequirement() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new IdentityRoleRequirement(
                        EnumSet.noneOf(EventArgumentRole.class), EnumSet.noneOf(EventArgumentRole.class)));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new IdentityRoleRequirement(EnumSet.of(TARGET), EnumSet.of(TARGET)));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new IdentityRoleRequirement(
                        EnumSet.of(TARGET), EnumSet.noneOf(EventArgumentRole.class), Map.of(BUYER, 2)));
    }

    /** REL-64: the commodity identifies a production decision; the decider may be a country or a cartel. */
    @Test
    void productionChangeIsSupportedAndNeedsTheCommodity() {
        var roles = new EventTypeRolePolicy();
        var type = EventType.PRODUCTION_CHANGE;
        Assertions.assertThat(roles.allows(type, EventArgumentRole.AUTHORITY)).isTrue();
        Assertions.assertThat(roles.allows(type, EventArgumentRole.BUYER)).isFalse();
        Assertions.assertThat(new EventTypeResolutionPolicy().supports(type)).isTrue();
    }
}
