package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

class RelationClaimValidatorTest {

    private static final String TEXT = "The Binance hack triggered the largest weekly ETF outflow since July.";
    private static final List<ArticleSegment> SEGMENTS = List.of(new ArticleSegment("P001", 0, TEXT.length(), TEXT));
    /** Drafts 0, 1 and 3 were accepted as mentions 0, 1 and 2; draft 2 was rejected. */
    private static final Map<Integer, Integer> MENTIONS = Map.of(0, 0, 1, 1, 3, 2);

    private final RelationClaimValidator validator = new RelationClaimValidator();

    @Test
    void acceptsAValidClaimAndMapsDraftIndexesToMentionIndexes() {
        var outcome = validator.validate(List.of(claim(d -> d)), MENTIONS, SEGMENTS);

        assertThat(outcome.rejected()).isEmpty();
        assertThat(outcome.claims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeMentionIndex()).isZero();
            assertThat(claim.effectMentionIndex()).isEqualTo(2);
            assertThat(claim.kind()).isEqualTo(RelationClaim.Kind.EXPLICIT);
            assertThat(claim.attribution()).isEqualTo(RelationClaim.Attribution.AUTHOR);
            assertThat(claim.attributedTo()).isNull();
            assertThat(claim.evidence())
                    .containsExactly(new RelationClaim.Evidence("P001", "hack triggered the largest"));
        });
    }

    @Test
    void rejectsEachInvalidClaimOnItsOwnWithAReason() {
        var drafts = List.of(
                claim(d -> d),
                claim(d -> with(d, null, d.effectDraftIndex())),
                claim(d -> with(d, 2, d.effectDraftIndex())),
                claim(d -> with(d, 3, 3)),
                claim(d -> copy(d, "SOMETIMES", d.attribution(), d.attributedTo(), d.cue(), d.hedged(), d.evidence())),
                claim(d -> copy(d, d.kind(), "ATTRIBUTED", null, d.cue(), d.hedged(), d.evidence())),
                claim(d -> copy(d, d.kind(), d.attribution(), d.attributedTo(), " ", d.hedged(), d.evidence())),
                claim(d -> copy(d, d.kind(), d.attribution(), d.attributedTo(), d.cue(), null, d.evidence())),
                claim(d -> copy(d, d.kind(), d.attribution(), d.attributedTo(), d.cue(), d.hedged(), List.of())),
                claim(d -> copy(
                        d,
                        d.kind(),
                        d.attribution(),
                        d.attributedTo(),
                        d.cue(),
                        d.hedged(),
                        List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P999", "triggered")))),
                claim(d -> copy(
                        d,
                        d.kind(),
                        d.attribution(),
                        d.attributedTo(),
                        d.cue(),
                        d.hedged(),
                        List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "caused a crash")))),
                claim(d -> d));

        var outcome = validator.validate(drafts, MENTIONS, SEGMENTS);

        assertThat(outcome.claims()).hasSize(1);
        assertThat(outcome.rejected())
                .extracting(RejectedRelationClaim::reason)
                .containsExactly(
                        "UNKNOWN_MENTION_KEY",
                        "MENTION_REJECTED",
                        "SELF_CLAIM",
                        "INVALID_KIND",
                        "MISSING_ATTRIBUTED_TO",
                        "INVALID_CUE",
                        "MISSING_FLAGS",
                        "INVALID_EVIDENCE",
                        "UNKNOWN_SEGMENT",
                        "QUOTE_NOT_IN_SEGMENT",
                        "DUPLICATE");
        assertThat(outcome.rejected())
                .extracting(RejectedRelationClaim::claimIndex)
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
    }

    @Test
    void comparesQuotesIgnoringWhitespaceAndTypographicQuotes() {
        var text = "Wells Fargo said Meta’s comments\ncaused its shares to roll over.";
        var segments = List.of(new ArticleSegment("P001", 0, text.length(), text));
        var draft = claim(d -> copy(
                d,
                d.kind(),
                "ATTRIBUTED",
                "Wells Fargo traders",
                "caused",
                d.hedged(),
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(
                        "P001", "Meta's comments  caused its shares"))));

        var outcome = validator.validate(List.of(draft), MENTIONS, segments);

        assertThat(outcome.rejected()).isEmpty();
        assertThat(outcome.claims())
                .singleElement()
                .satisfies(claim -> assertThat(claim.attributedTo()).isEqualTo("Wells Fargo traders"));
    }

    @Test
    void keepsAtMostTenClaimsPerArticle() {
        // Three accepted drafts (0, 1, 3) give exactly 12 distinct (cause, effect, kind) claims.
        var drafts = new ArrayList<RelationClaimDraft>();
        for (var kind : List.of("EXPLICIT", "IMPLIED")) {
            for (var cause : List.of(0, 1, 3)) {
                for (var effect : List.of(0, 1, 3)) {
                    if (!cause.equals(effect)) {
                        var base = claim(d -> d);
                        drafts.add(with(
                                copy(
                                        base,
                                        kind,
                                        base.attribution(),
                                        base.attributedTo(),
                                        base.cue(),
                                        base.hedged(),
                                        base.evidence()),
                                cause,
                                effect));
                    }
                }
            }
        }

        var outcome = validator.validate(drafts, MENTIONS, SEGMENTS);

        assertThat(outcome.claims()).hasSize(RelationClaimValidator.MAX_CLAIMS_PER_ARTICLE);
        assertThat(outcome.rejected())
                .extracting(RejectedRelationClaim::reason)
                .containsExactly("TOO_MANY_CLAIMS", "TOO_MANY_CLAIMS");
    }

    private static RelationClaimDraft claim(UnaryOperator<RelationClaimDraft> change) {
        return change.apply(new RelationClaimDraft(
                "E1",
                "E4",
                0,
                3,
                "EXPLICIT",
                "triggered",
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "hack triggered the largest"))));
    }

    private static RelationClaimDraft with(RelationClaimDraft d, Integer cause, Integer effect) {
        return new RelationClaimDraft(
                d.causeKey(),
                d.effectKey(),
                cause,
                effect,
                d.kind(),
                d.cue(),
                d.attribution(),
                d.attributedTo(),
                d.hedged(),
                d.negated(),
                d.mechanism(),
                d.evidence());
    }

    private static RelationClaimDraft copy(
            RelationClaimDraft d,
            String kind,
            String attribution,
            String attributedTo,
            String cue,
            Boolean hedged,
            List<RelationClaimDraft.RelationClaimEvidenceDraft> evidence) {
        return new RelationClaimDraft(
                d.causeKey(),
                d.effectKey(),
                d.causeDraftIndex(),
                d.effectDraftIndex(),
                kind,
                cue,
                attribution,
                attributedTo,
                hedged,
                d.negated(),
                d.mechanism(),
                evidence);
    }
}
