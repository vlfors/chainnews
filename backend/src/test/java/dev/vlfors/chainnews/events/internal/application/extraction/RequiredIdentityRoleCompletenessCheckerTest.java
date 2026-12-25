package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ASSET;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.FACILITY;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ORGANIZATION;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.PRODUCT;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.RECIPIENT;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.SERVICE;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.VEHICLE;
import static org.assertj.core.api.Assertions.assertThat;

class RequiredIdentityRoleCompletenessCheckerTest {

    private final RequiredIdentityRoleCompletenessChecker checker = new RequiredIdentityRoleCompletenessChecker();

    @Test
    void acceptsMentionWithEveryRequiredRole() {
        var result = checker.check(draft(EventType.MARKET_MOVEMENT, argument(ASSET, "Bitcoin")));

        assertThat(result.complete()).isTrue();
        assertThat(result).isEqualTo(RequiredRoleCompleteness.COMPLETE);
    }

    @Test
    void reportsMissingAssetForMarketMovement() {
        var result = checker.check(draft(EventType.MARKET_MOVEMENT));

        assertThat(result.complete()).isFalse();
        assertThat(result.missingAllOf()).containsExactly(ASSET);
        assertThat(result.missingAnyOf()).isEmpty();
        assertThat(result.requestedRoles()).containsExactly(ASSET);
    }

    @Test
    void reportsMissingRecipientForFunding() {
        var result = checker.check(draft(EventType.FUNDING, argument(EventArgumentRole.INVESTOR, "Paradigm")));

        assertThat(result.missingAllOf()).containsExactly(RECIPIENT);
    }

    @Test
    void closesAnyOfWithOneAllowedRole() {
        var missing = checker.check(draft(EventType.ACCIDENT));
        var closed = checker.check(draft(EventType.ACCIDENT, argument(VEHICLE, "Flight 12")));

        assertThat(missing.missingAnyOf()).containsExactly(FACILITY, VEHICLE);
        assertThat(closed.complete()).isTrue();
    }

    @Test
    void reportsAnyOfTogetherWithMissingAllOf() {
        var result = checker.check(draft(EventType.TECHNOLOGY_ADOPTION));

        assertThat(result.missingAllOf()).containsExactly(EventArgumentRole.ADOPTER);
        assertThat(result.missingAnyOf()).containsExactly(PRODUCT, SERVICE);
    }

    @Test
    void mergerRequiresTwoDifferentOrganizations() {
        var none = checker.check(draft(EventType.MERGER));
        var one = checker.check(draft(EventType.MERGER, argument(ORGANIZATION, "Acme")));
        var two =
                checker.check(draft(EventType.MERGER, argument(ORGANIZATION, "Acme"), argument(ORGANIZATION, "Beta")));

        assertThat(none.missingAllOf()).containsExactly(ORGANIZATION);
        assertThat(none.insufficientCardinality()).isEqualTo(Map.of(ORGANIZATION, 2));
        assertThat(one.missingAllOf()).isEmpty();
        assertThat(one.insufficientCardinality()).isEqualTo(Map.of(ORGANIZATION, 2));
        assertThat(two.complete()).isTrue();
    }

    @Test
    void repeatedOrBlankNamesDoNotCloseCardinality() {
        var result = checker.check(draft(
                EventType.MERGER,
                argument(ORGANIZATION, "Acme"),
                argument(ORGANIZATION, "  ACME "),
                argument(ORGANIZATION, " ")));

        assertThat(result.insufficientCardinality()).isEqualTo(Map.of(ORGANIZATION, 2));
    }

    @Test
    void blankValueDoesNotSatisfyRequiredRole() {
        var result = checker.check(draft(EventType.MARKET_MOVEMENT, argument(ASSET, "")));

        assertThat(result.requestedRoles()).isEqualTo(Set.of(ASSET));
    }

    private static EventMentionDraft draft(EventType type, EventArgumentDraft... arguments) {
        return new EventMentionDraft(
                type,
                "statement",
                EventModality.OCCURRED,
                null,
                Arrays.asList(arguments),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }

    private static EventArgumentDraft argument(EventArgumentRole role, String value) {
        return new EventArgumentDraft(role, value, "P001");
    }
}
