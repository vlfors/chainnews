package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RelationClaimSideCheckTest {

    @Test
    void defersAnAttributedClaimWhoseCauseIsTheSourcesOwnStatement() {
        // Day 19 pair 5: "Traders at Wells Fargo said Meta's comments ... caused its shares to roll over".
        assertThat(RelationClaimSideCheck.deferralReason(
                        "ATTRIBUTED",
                        "Wells Fargo",
                        "PUBLIC_STATEMENT",
                        List.of("Wells Fargo", "Meta’s comments about its need for AI funding")))
                .contains(RelationClaimSideCheck.REPORTER_AS_CAUSE);
    }

    @Test
    void matchesTheSourceAsWholeWordsIgnoringCaseAndWhitespace() {
        assertThat(RelationClaimSideCheck.deferralReason(
                        "ATTRIBUTED", "wells  fargo", "PUBLIC_STATEMENT", List.of("Traders at Wells Fargo")))
                .contains(RelationClaimSideCheck.REPORTER_AS_CAUSE);
        assertThat(RelationClaimSideCheck.deferralReason(
                        "ATTRIBUTED", "US officials", "PUBLIC_STATEMENT", List.of("USDC issuer")))
                .isEmpty();
    }

    @Test
    void keepsTheClaimWhenTheStatementBelongsToSomeoneElse() {
        // A statement by another actor may be a real cause: "Meta said it needs funding" -> shares fell.
        assertThat(RelationClaimSideCheck.deferralReason(
                        "ATTRIBUTED", "Wells Fargo", "PUBLIC_STATEMENT", List.of("Meta Platforms")))
                .isEmpty();
    }

    @Test
    void keepsAuthorClaimsAndCausesThatAreNotStatements() {
        assertThat(RelationClaimSideCheck.deferralReason("AUTHOR", null, "PUBLIC_STATEMENT", List.of("Wells Fargo")))
                .isEmpty();
        assertThat(RelationClaimSideCheck.deferralReason(
                        "ATTRIBUTED", "Wells Fargo", "MARKET_MOVEMENT", List.of("Wells Fargo")))
                .isEmpty();
        assertThat(RelationClaimSideCheck.deferralReason("ATTRIBUTED", " ", "PUBLIC_STATEMENT", List.of("Wells Fargo")))
                .isEmpty();
    }
}
