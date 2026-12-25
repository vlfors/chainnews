package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RelationPropositionValidatorTest {
    private static final String CAUSAL = "Oil prices jumped after Brent rose 6%.";
    private static final String CHRONOLOGY = "Oil prices jumped after Brent rose 6%.";
    private static final List<ArticleSegment> SEGMENTS =
            List.of(new ArticleSegment("P001", 0, CAUSAL.length(), CAUSAL));
    private static final Map<Integer, Integer> MENTIONS = Map.of(0, 0, 1, 1);

    private final RelationPropositionValidator validator = new RelationPropositionValidator();

    @Test
    void theSameWordAfterIsAPropositionOnlyWhenTheTextPresentsAnExplanation() {
        var explained = validator.validate(List.of(draft(true, "SUPPORTS", false, "after")), MENTIONS, SEGMENTS);
        var chronology = validator.validate(List.of(draft(false, "SUPPORTS", false, "after")), MENTIONS, SEGMENTS);

        assertThat(explained.rejected()).isEmpty();
        assertThat(explained.claims()).singleElement().satisfies(claim -> {
            assertThat(claim.positiveProposition()).isTrue();
            assertThat(claim.cue()).isEqualTo("after");
            assertThat(claim.kind()).isNull();
        });
        assertThat(chronology.claims()).isEmpty();
        assertThat(chronology.rejected())
                .extracting(RejectedRelationClaim::reason)
                .containsExactly("NOT_AN_EXPLANATION");
    }

    @Test
    void becauseWithDenialIsStoredAndIsNotAPositiveProposition() {
        var text = "Solana fell because the SEC did not sue the exchange.";
        var segments = List.of(new ArticleSegment("P001", 0, text.length(), text));
        var outcome = validator.validate(
                List.of(draft(true, "DENIES", true, "because", "Solana fell because the SEC did not sue")),
                MENTIONS,
                segments);

        assertThat(outcome.rejected()).isEmpty();
        assertThat(outcome.claims()).singleElement().satisfies(claim -> {
            assertThat(claim.polarity()).isEqualTo(RelationClaim.Polarity.DENIES);
            assertThat(claim.negated()).isTrue();
            assertThat(claim.positiveProposition()).isFalse();
        });
    }

    @Test
    void anUnboundMentionDoesNotCreateAProposition() {
        var outcome = validator.validate(List.of(draft(true, "SUPPORTS", false, null)), Map.of(1, 0), SEGMENTS);

        assertThat(outcome.claims()).isEmpty();
        assertThat(outcome.rejected()).extracting(RejectedRelationClaim::reason).containsExactly("MENTION_REJECTED");
    }

    @Test
    void aPositivePropositionWithoutACueIsAccepted() {
        var outcome = validator.validate(List.of(draft(true, "SUPPORTS", false, null)), MENTIONS, SEGMENTS);

        assertThat(outcome.rejected()).isEmpty();
        assertThat(outcome.claims()).singleElement().satisfies(claim -> {
            assertThat(claim.cue()).isNull();
            assertThat(claim.positiveProposition()).isTrue();
            assertThat(claim.contractVersion()).isEqualTo(RelationClaim.PROPOSITION_CONTRACT);
        });
    }

    @Test
    void speechActEndpointBindsToTheOnlyNestedConcreteContent() {
        var mentions = List.of(
                mention(
                        EventType.PUBLIC_STATEMENT,
                        "Analysts said the jump in oil prices pushed investors out of risk assets"),
                mention(EventType.MARKET_MOVEMENT, "jump in oil prices"),
                mention(EventType.MARKET_MOVEMENT, "Bitcoin fell"));
        var proxy = validator.validate(List.of(draft(0, 2)), Map.of(0, 0, 1, 1, 2, 2), SEGMENTS, mentions);
        var content = validator.validate(List.of(draft(1, 2)), Map.of(0, 0, 1, 1, 2, 2), SEGMENTS, mentions);

        assertThat(proxy.rejected()).isEmpty();
        assertThat(proxy.claims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeMentionIndex()).isEqualTo(1);
            assertThat(claim.effectMentionIndex()).isEqualTo(2);
        });
        assertThat(content.rejected()).isEmpty();
        assertThat(content.claims()).hasSize(1);
    }

    @Test
    void speechActWithSeveralNestedContentsRemainsAmbiguous() {
        var mentions = List.of(
                mention(EventType.PUBLIC_STATEMENT, "Analysts said oil prices jumped and Bitcoin fell"),
                mention(EventType.MARKET_MOVEMENT, "oil prices jumped"),
                mention(EventType.MARKET_MOVEMENT, "Bitcoin fell"),
                mention(EventType.MARKET_MOVEMENT, "technology shares declined"));

        var outcome = validator.validate(List.of(draft(0, 3)), Map.of(0, 0, 1, 1, 2, 2, 3, 3), SEGMENTS, mentions);

        assertThat(outcome.claims()).isEmpty();
        assertThat(outcome.rejected())
                .extracting(RejectedRelationClaim::reason)
                .containsExactly("SPEECH_ACT_PROXY_ENDPOINT");
    }

    @Test
    void preservesEveryDistinctStepAndTheSeparatelyAssertedEndToEndClaim() {
        var text = "The price jump revived inflation fears, which pushed investors out of risk assets. "
                + "The article separately attributes the asset decline to the price jump.";
        var segments = List.of(new ArticleSegment("P001", 0, text.length(), text));
        var mentions = List.of(
                mention(EventType.MARKET_MOVEMENT, "the price jump"),
                new EventMentionDraft(
                        null,
                        "inflation fears revived",
                        EventModality.OCCURRED,
                        null,
                        List.of(),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P001")),
                        "INFLATION FEARS REVIVAL"),
                mention(EventType.FUND_FLOW, "investors moved out of risk assets"),
                mention(EventType.MARKET_MOVEMENT, "the asset declined"));
        var quote = "The price jump revived inflation fears, which pushed investors out of risk assets";
        var directQuote = "The article separately attributes the asset decline to the price jump";
        var drafts = List.of(
                chainDraft(0, 1, quote, null),
                chainDraft(1, 2, quote, null),
                chainDraft(2, 3, quote, null),
                chainDraft(0, 3, directQuote, "price jump -> inflation fears -> risk-asset outflow -> asset decline"));

        var outcome = validator.validate(drafts, Map.of(0, 0, 1, 1, 2, 2, 3, 3), segments, mentions);

        assertThat(outcome.rejected()).isEmpty();
        assertThat(outcome.claims())
                .extracting(claim -> claim.causeMentionIndex() + ">" + claim.effectMentionIndex())
                .containsExactly("0>1", "1>2", "2>3", "0>3");
        assertThat(outcome.claims().get(3).mechanism())
                .isEqualTo("price jump -> inflation fears -> risk-asset outflow -> asset decline");
    }

    @Test
    void keepsDistinctEvidenceForTheSameEndpointsAndRejectsOnlyAnExactDuplicate() {
        var first = chainDraft(0, 1, "Oil prices jumped after Brent", "supply tightened");
        var second = chainDraft(0, 1, "Oil prices jumped after Brent rose", "risk premium increased");

        var outcome = validator.validate(List.of(first, second, first), MENTIONS, SEGMENTS);

        assertThat(outcome.claims())
                .extracting(RelationClaim::mechanism)
                .containsExactly("supply tightened", "risk premium increased");
        assertThat(outcome.rejected()).extracting(RejectedRelationClaim::reason).containsExactly("DUPLICATE");
    }

    private static RelationClaimDraft draft(boolean presents, String polarity, boolean negated, String cue) {
        return draft(presents, polarity, negated, cue, "Oil prices jumped after Brent");
    }

    private static RelationClaimDraft draft(
            boolean presents, String polarity, boolean negated, String cue, String quote) {
        return new RelationClaimDraft(
                null,
                null,
                0,
                1,
                null,
                cue,
                "AUTHOR",
                null,
                false,
                negated,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", quote)),
                presents,
                polarity);
    }

    private static RelationClaimDraft draft(int cause, int effect) {
        return new RelationClaimDraft(
                null,
                null,
                cause,
                effect,
                null,
                null,
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "Oil prices jumped after Brent")),
                true,
                "SUPPORTS");
    }

    private static RelationClaimDraft chainDraft(int cause, int effect, String quote, String mechanism) {
        return new RelationClaimDraft(
                null,
                null,
                cause,
                effect,
                null,
                null,
                "ATTRIBUTED",
                "article source",
                false,
                false,
                mechanism,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", quote)),
                true,
                "SUPPORTS");
    }

    private static EventMentionDraft mention(EventType type, String statement) {
        return new EventMentionDraft(
                type,
                statement,
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }
}
