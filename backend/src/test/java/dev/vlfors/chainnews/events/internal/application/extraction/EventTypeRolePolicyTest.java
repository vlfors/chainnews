package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventTypeRolePolicyTest {

    private final EventTypeRolePolicy policy = new EventTypeRolePolicy();

    @ParameterizedTest
    @EnumSource(EventType.class)
    void definesAtLeastOneAllowedRoleForEveryEventType(EventType type) {
        assertThat(policy.allowedRoles(type)).isNotEmpty();
    }

    @Test
    void usesEveryDeclaredRoleInAtLeastOneEventType() {
        var usedRoles = Arrays.stream(EventType.values())
                .flatMap(type -> policy.allowedRoles(type).stream())
                .collect(Collectors.toSet());

        assertThat(usedRoles).containsExactlyInAnyOrder(EventArgumentRole.values());
    }

    @Test
    void definesFinanceRoles() {
        assertThat(policy.allowedRoles(EventType.ACQUISITION))
                .containsExactlyInAnyOrder(EventArgumentRole.BUYER, EventArgumentRole.SELLER, EventArgumentRole.TARGET);
        assertThat(policy.allowedRoles(EventType.FUNDING))
                .containsExactlyInAnyOrder(EventArgumentRole.INVESTOR, EventArgumentRole.RECIPIENT);
        assertThat(policy.allowedRoles(EventType.CREDIT_RATING_CHANGE))
                .containsExactlyInAnyOrder(
                        EventArgumentRole.RATING_AGENCY, EventArgumentRole.RATED_ENTITY, EventArgumentRole.ISSUER);
    }

    @Test
    void definesTechnologyRoles() {
        assertThat(policy.allowedRoles(EventType.CYBER_ATTACK))
                .containsExactlyInAnyOrder(
                        EventArgumentRole.ATTACKER, EventArgumentRole.TARGET, EventArgumentRole.AFFECTED_PARTY);
        assertThat(policy.allowedRoles(EventType.SERVICE_OUTAGE))
                .containsExactlyInAnyOrder(
                        EventArgumentRole.OPERATOR, EventArgumentRole.SERVICE, EventArgumentRole.AFFECTED_PARTY);
        assertThat(policy.allowedRoles(EventType.TECHNOLOGY_ADOPTION))
                .containsExactlyInAnyOrder(
                        EventArgumentRole.ADOPTER,
                        EventArgumentRole.DEVELOPER,
                        EventArgumentRole.PRODUCT,
                        EventArgumentRole.SERVICE);
        assertThat(policy.allowedRoles(EventType.VULNERABILITY_DISCLOSURE))
                .contains(EventArgumentRole.RESEARCHER, EventArgumentRole.PRODUCT, EventArgumentRole.AFFECTED_PARTY);
    }

    @Test
    void definesRegulatoryAndLegalRoles() {
        assertThat(policy.allowedRoles(EventType.REGULATORY_ENFORCEMENT))
                .containsExactlyInAnyOrder(
                        EventArgumentRole.AUTHORITY, EventArgumentRole.SUBJECT, EventArgumentRole.AFFECTED_PARTY);
        assertThat(policy.allowedRoles(EventType.LEGAL_PROCEEDING))
                .contains(EventArgumentRole.PLAINTIFF, EventArgumentRole.DEFENDANT, EventArgumentRole.AUTHORITY);
    }

    @Test
    void definesEmergencyRoles() {
        assertThat(policy.allowedRoles(EventType.ACCIDENT))
                .contains(EventArgumentRole.VEHICLE, EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY);
        assertThat(policy.allowedRoles(EventType.NATURAL_DISASTER))
                .containsExactlyInAnyOrder(EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY);
        assertThat(policy.allowedRoles(EventType.HAZARDOUS_MATERIAL_RELEASE))
                .contains(EventArgumentRole.FACILITY, EventArgumentRole.LOCATION, EventArgumentRole.AFFECTED_PARTY);
    }

    @Test
    void rejectsAValidRoleWhenItDoesNotBelongToTheEventType() {
        assertThat(policy.allows(EventType.ACQUISITION, EventArgumentRole.LOCATION))
                .isFalse();
    }

    @Test
    void exposesImmutableRoleSets() {
        Set<EventArgumentRole> roles = policy.allowedRoles(EventType.FUNDING);

        assertThatThrownBy(() -> roles.add(EventArgumentRole.LOCATION))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
