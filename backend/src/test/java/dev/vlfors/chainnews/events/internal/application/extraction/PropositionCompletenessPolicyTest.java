package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PropositionCompletenessPolicyTest {
    @Test
    void retriesACausalLookingTitleWhenItsEndpointPairWasOmitted() {
        var article = article("Bitcoin slides as oil spike revives inflation fears");
        var mentions = List.of(
                mention("Bitcoin fell 5%", "BITCOIN_PRICE_DECLINE"),
                mention("the jump in oil prices", "OIL_PRICE_JUMP"),
                mention("revived inflation fears", "INFLATION_FEAR"));
        var intermediate = new RelationClaimDraft(
                "M2", "M3", 1, 2, null, "revives", "AUTHOR", null, false, false, null, List.of(), true, "SUPPORTS");

        assertThat(PropositionCompletenessPolicy.needsRepair(article, mentions, List.of()))
                .isTrue();
        assertThat(PropositionCompletenessPolicy.needsRepair(article, mentions, List.of(intermediate)))
                .isTrue();
    }

    @Test
    void doesNotRetryOnceATitleEndpointPairWasReturnedOrForPlainChronology() {
        var causal = article("Brent jumps after Saudi output cut");
        var mentions = List.of(
                mention("Brent crude rose 6%", "BRENT_PRICE_RISE"), mention("Saudi production cut", "PRODUCTION_CUT"));
        var claim = new RelationClaimDraft(
                "M2", "M1", 1, 0, null, "after", "AUTHOR", null, false, false, null, List.of(), true, "SUPPORTS");

        assertThat(PropositionCompletenessPolicy.needsRepair(causal, mentions, List.of(claim)))
                .isFalse();
        assertThat(PropositionCompletenessPolicy.needsRepair(
                        article("Brent and Saudi weekly update"), mentions, List.of()))
                .isFalse();
        assertThat(PropositionCompletenessPolicy.needsRepair(article("Brent update on Monday"), mentions, List.of()))
                .isFalse();
    }

    @Test
    void understandsActiveCausalTitleDirectionWithoutAcceptingTheReverse() {
        var article = article("Oil spike pushes Bitcoin lower");
        var mentions = List.of(
                mention("the spike in oil prices", "OIL_PRICE_JUMP"),
                mention("Bitcoin fell sharply", "BITCOIN_PRICE_DECLINE"));
        var forward = new RelationClaimDraft(
                "M1", "M2", 0, 1, null, "pushes", "AUTHOR", null, false, false, null, List.of(), true, "SUPPORTS");
        var reverse = new RelationClaimDraft(
                "M2", "M1", 1, 0, null, "pushes", "AUTHOR", null, false, false, null, List.of(), true, "SUPPORTS");

        assertThat(PropositionCompletenessPolicy.needsRepair(article, mentions, List.of(forward)))
                .isFalse();
        assertThat(PropositionCompletenessPolicy.needsRepair(article, mentions, List.of(reverse)))
                .isTrue();
    }

    @Test
    void compactApprovalTitleStillFindsTheSpecificEndpointWithoutMergingOppositeMovement() {
        var article = article("Neurava developer shares gain after approval");
        var approval = mention("regulatory approval", "REGULATORY_APPROVAL");
        var rise = mention("Shares of Neurava's developer rose 9%", "SHARE_RISE");
        var fall = mention("Shares of Neurava's developer fell 9%", "SHARE_FALL");

        assertThat(PropositionCompletenessPolicy.needsRepair(article, List.of(rise, approval), List.of()))
                .isTrue();
        assertThat(PropositionCompletenessPolicy.needsRepair(article, List.of(fall, approval), List.of()))
                .isFalse();
    }

    private static ArticleForExtraction article(String title) {
        return new ArticleForExtraction(
                UUID.randomUUID(), title, Instant.parse("2026-11-03T09:00:00Z"), "en", "Source-bound article body.");
    }

    private static EventMentionDraft mention(String statement, String label) {
        return new EventMentionDraft(
                EventType.MARKET_MOVEMENT,
                statement,
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")),
                label);
    }
}
