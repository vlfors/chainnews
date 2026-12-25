package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractor;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractorMetadata;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractArticleEventsRelationClaimsTest {

    private static final String CONTENT = "Bitcoin rose 5% on Monday. Paradigm invested in Acme.";

    @Test
    void keepsClaimsBetweenAcceptedMentionsAndRejectsClaimsOnRejectedDrafts() {
        var bitcoin = draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P001",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001"));
        var broken = draft(
                EventType.MARKET_MOVEMENT,
                "Ether fell",
                "P099",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Ether", "P099"));
        var funding = draft(
                EventType.FUNDING,
                "Paradigm invested in Acme",
                "P002",
                new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002"));
        var extractor = new FakeEventExtractor(List.of(bitcoin, broken, funding))
                .withClaims(List.of(
                        claim("E3", "E1", 2, 0, "Paradigm invested in Acme"),
                        claim("E2", "E1", 1, 0, "Bitcoin rose 5%")));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(), extractor, new EventMentionDraftConverter(new EventMentionValidator()))
                .execute(article());

        assertThat(result.mentions())
                .extracting(EventMention::statement)
                .containsExactly("Bitcoin rose 5%", "Paradigm invested in Acme");
        assertThat(result.rejectedMentions())
                .extracting(RejectedEventMention::draftIndex)
                .containsExactly(1);
        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeMentionIndex()).isEqualTo(1);
            assertThat(claim.effectMentionIndex()).isZero();
            assertThat(claim.kind()).isEqualTo(RelationClaim.Kind.IMPLIED);
        });
        assertThat(result.rejectedRelationClaims()).containsExactly(new RejectedRelationClaim(1, "MENTION_REJECTED"));
    }

    @Test
    void anArticleWithoutClaimsHasEmptyClaimLists() {
        var bitcoin = draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P001",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001"));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        new FakeEventExtractor(List.of(bitcoin)),
                        new EventMentionDraftConverter(new EventMentionValidator()))
                .execute(article());

        assertThat(result.relationClaims()).isEmpty();
        assertThat(result.rejectedRelationClaims()).isEmpty();
    }

    @Test
    void aStructuralPropositionFailureAsksForOneRepairAndAMissingExplanationDoesNot() {
        var broken = new FakeEventExtractor(List.of(draft(
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001"))))
                .withClaims(List.of(new RelationClaimDraft(
                        "E9",
                        "E1",
                        null,
                        0,
                        null,
                        "after",
                        "AUTHOR",
                        null,
                        false,
                        false,
                        null,
                        List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "Bitcoin rose 5%")))));
        var repaired = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        broken,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());
        assertThat(broken.extractCalls()).isEqualTo(2);
        assertThat(repaired.modelCalls()).isEqualTo(2);
        assertThat(repaired.propositionFunnel().rejectionReasons()).containsEntry("UNKNOWN_MENTION_KEY", 1);

        var chronology = new FakeEventExtractor(List.of(
                        draft(
                                EventType.MARKET_MOVEMENT,
                                "Bitcoin rose 5%",
                                "P001",
                                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001")),
                        draft(
                                EventType.FUNDING,
                                "Paradigm invested in Acme",
                                "P002",
                                new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                                new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002"))))
                .withClaims(List.of(new RelationClaimDraft(
                        "E1",
                        "E2",
                        0,
                        1,
                        null,
                        "after",
                        "AUTHOR",
                        null,
                        false,
                        false,
                        null,
                        List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "Bitcoin rose 5%")),
                        false,
                        "SUPPORTS")));
        var kept = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        chronology,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());
        assertThat(chronology.extractCalls()).isEqualTo(1);
        assertThat(kept.modelCalls()).isEqualTo(1);
        assertThat(kept.propositionFunnel().rejectionReasons()).containsEntry("NOT_AN_EXPLANATION", 1);
    }

    @Test
    void aPropositionPassFollowsTheAuthorsExplanationAndNotTheWordAfter() {
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001")),
                draft(
                        EventType.FUNDING,
                        "Paradigm invested in Acme",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                        new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002")));
        var explained = new RelationClaimDraft(
                "M1",
                "M2",
                0,
                1,
                null,
                "after",
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "Bitcoin rose 5%")),
                true,
                "SUPPORTS");
        var positive = new FakeEventExtractor(mentions).withPropositionPass(List.of(explained));
        var accepted = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        positive,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());
        assertThat(positive.extractCalls()).isEqualTo(1);
        assertThat(positive.propositionCalls()).isEqualTo(1);
        assertThat(accepted.modelCalls()).isEqualTo(2);
        assertThat(accepted.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.authorPresentsAsExplanation()).isTrue();
            assertThat(claim.polarity()).isEqualTo(RelationClaim.Polarity.SUPPORTS);
            assertThat(claim.causeMentionIndex()).isZero();
            assertThat(claim.effectMentionIndex()).isEqualTo(1);
        });

        var negative = new FakeEventExtractor(mentions).withPropositionPass(List.of());
        var kept = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        negative,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());
        assertThat(negative.propositionCalls()).isEqualTo(1);
        assertThat(kept.modelCalls()).isEqualTo(2);
        assertThat(kept.relationClaims()).isEmpty();
        assertThat(kept.rejectedRelationClaims()).isEmpty();
        assertThat(kept.propositionFunnel().rejectionReasons()).doesNotContainKey("NOT_AN_EXPLANATION");
    }

    @Test
    void oneBoundedCompletenessPassCanRecoverATitleEndpointProposition() {
        var content = "Brent crude rose 6%. Saudi output cut tightened supply.";
        var article = new ArticleForExtraction(
                UUID.randomUUID(),
                "Brent jumps after Saudi output cut",
                Instant.parse("2026-11-03T09:00:00Z"),
                "en",
                content);
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Brent crude rose 6%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Brent crude", "P001")),
                draft(
                        EventType.PRODUCTION_CHANGE,
                        "Saudi output cut",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.ORGANIZATION, "Saudi", "P002"),
                        new EventArgumentDraft(EventArgumentRole.ASSET, "output", "P002")));
        var recovered = new RelationClaimDraft(
                "M2",
                "M1",
                1,
                0,
                null,
                "after",
                "AUTHOR",
                null,
                false,
                false,
                "tighter supply",
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(
                        "P002", "Saudi output cut tightened supply.")),
                true,
                "SUPPORTS");
        var extractor = new FakeEventExtractor(mentions)
                .withPropositionPass(List.of())
                .withPropositionCompletenessRepair(List.of(recovered));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article);

        assertThat(extractor.propositionCalls()).isEqualTo(1);
        assertThat(extractor.propositionCompletenessCalls()).isEqualTo(1);
        assertThat(result.modelCalls()).isEqualTo(3);
        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeMentionIndex()).isEqualTo(1);
            assertThat(claim.effectMentionIndex()).isZero();
        });
    }

    @Test
    void attributedLeadOutcomeKeepsAdjacentAndEndToEndClaimsWithTheExactClause() {
        var content = "Shares of Neurava's developer rose 9%. "
                + "The company said the regulatory approval caused investors to reprice its hospital sales outlook.";
        var article = new ArticleForExtraction(
                UUID.randomUUID(),
                "Neurava developer shares gain after approval",
                Instant.parse("2026-11-21T09:00:00Z"),
                "en",
                content);
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Shares of Neurava's developer rose 9%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Neurava's developer", "P001")),
                draft(
                        EventType.PUBLIC_STATEMENT,
                        "The company said the regulatory approval caused investors to reprice its hospital sales outlook",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.ORGANIZATION, "The company", "P002")),
                draft(
                        EventType.REGULATORY_DECISION,
                        "regulatory approval",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.AUTHORITY, "regulatory", "P002"),
                        new EventArgumentDraft(EventArgumentRole.SUBJECT, "approval", "P002")),
                new EventMentionDraft(
                        null,
                        "investors reprice its hospital sales outlook",
                        EventModality.OCCURRED,
                        null,
                        List.of(),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P002")),
                        "SALES OUTLOOK REVALUATION"));
        var quote = "The company said the regulatory approval caused investors to reprice its hospital sales outlook.";
        var adjacent = new RelationClaimDraft(
                "M3",
                "M4",
                2,
                3,
                null,
                "caused",
                "ATTRIBUTED",
                "The company",
                false,
                false,
                "approval -> sales-outlook revaluation",
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P002", quote)),
                true,
                "SUPPORTS");
        var endToEnd = new RelationClaimDraft(
                "M3",
                "M1",
                2,
                0,
                null,
                "caused",
                "ATTRIBUTED",
                "The company",
                false,
                false,
                "approval -> sales-outlook revaluation -> share-price rise",
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P002", quote)),
                true,
                "SUPPORTS");
        var extractor = new FakeEventExtractor(mentions)
                .withPropositionPass(List.of(adjacent))
                .withPropositionCompletenessRepair(List.of(endToEnd));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article);

        assertThat(extractor.propositionCompletenessCalls()).isEqualTo(1);
        assertThat(result.relationClaims())
                .extracting(claim -> claim.causeMentionIndex() + ">" + claim.effectMentionIndex())
                .containsExactly("2>3", "2>0");
        assertThat(result.relationClaims()).allSatisfy(claim -> {
            assertThat(claim.attribution()).isEqualTo(RelationClaim.Attribution.ATTRIBUTED);
            assertThat(claim.attributedTo()).isEqualTo("The company");
            assertThat(claim.evidence())
                    .singleElement()
                    .satisfies(evidence -> assertThat(evidence.quote()).isEqualTo(quote));
        });
    }

    @Test
    void anInvalidForwardPropositionCannotSuppressTheCompletenessPass() {
        var content = "Brent crude rose 6%. Saudi output cut tightened supply.";
        var article = new ArticleForExtraction(
                UUID.randomUUID(),
                "Brent jumps after Saudi output cut",
                Instant.parse("2026-11-03T09:00:00Z"),
                "en",
                content);
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Brent crude rose 6%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Brent crude", "P001")),
                draft(
                        EventType.PRODUCTION_CHANGE,
                        "Saudi output cut",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.ORGANIZATION, "Saudi", "P002"),
                        new EventArgumentDraft(EventArgumentRole.ASSET, "output", "P002")));
        var invalid = new RelationClaimDraft(
                "M2",
                "M1",
                1,
                0,
                null,
                "after",
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(
                        "P002", "quote that is absent from the article")),
                true,
                "SUPPORTS");
        var recovered = new RelationClaimDraft(
                "M2",
                "M1",
                1,
                0,
                null,
                "after",
                "AUTHOR",
                null,
                false,
                false,
                "tighter supply",
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(
                        "P002", "Saudi output cut tightened supply.")),
                true,
                "SUPPORTS");
        var extractor = new FakeEventExtractor(mentions)
                .withClaims(List.of(invalid))
                .withPropositionCompletenessRepair(List.of(recovered));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article);

        assertThat(extractor.propositionCompletenessCalls()).isEqualTo(1);
        assertThat(extractor.receivedCompletenessClaims()).isEmpty();
        assertThat(result.relationClaims())
                .singleElement()
                .satisfies(claim -> assertThat(claim.positiveProposition()).isTrue());
        assertThat(result.rejectedRelationClaims()).contains(new RejectedRelationClaim(0, "QUOTE_NOT_IN_SEGMENT"));
    }

    @Test
    void propositionMergeKeepsDistinctSourceGroundedEvidenceForTheSameEndpoints() {
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001")),
                draft(
                        EventType.FUNDING,
                        "Paradigm invested in Acme",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                        new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002")));
        var first = proposition(0, 1, "P001", "Bitcoin rose 5%", "first stated mechanism");
        var second = proposition(0, 1, "P002", "Paradigm invested in Acme", "second stated mechanism");
        var extractor =
                new FakeEventExtractor(mentions).withClaims(List.of(first)).withPropositionPass(List.of(second));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());

        assertThat(result.relationClaims())
                .extracting(RelationClaim::mechanism)
                .containsExactly("first stated mechanism", "second stated mechanism");
    }

    @Test
    void aCoveragePassAppendsOnlyMissingMentionsBeforeThePropositionPass() {
        var bitcoin = draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P001",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001"));
        var funding = draft(
                EventType.FUNDING,
                "Paradigm invested in Acme",
                "P002",
                new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002"));
        var proposition = new RelationClaimDraft(
                "M2",
                "M1",
                1,
                0,
                null,
                null,
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P002", "Paradigm invested in Acme")),
                true,
                "SUPPORTS");
        var extractor = new FakeEventExtractor(List.of(bitcoin))
                .withCoveragePass(List.of(bitcoin, funding))
                .withPropositionPass(List.of(proposition));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());

        assertThat(extractor.coverageCalls()).isEqualTo(1);
        assertThat(extractor.receivedPropositionMentions()).containsExactly(bitcoin, funding);
        assertThat(result.mentions())
                .extracting(EventMention::statement)
                .containsExactly("Bitcoin rose 5%", "Paradigm invested in Acme");
        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeMentionIndex()).isEqualTo(1);
            assertThat(claim.effectMentionIndex()).isZero();
        });
        assertThat(result.modelCalls()).isEqualTo(3);
    }

    @Test
    void causalEndpointRecoveryAddsAMissingCauseBeforeThePropositionPass() {
        var effect = draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P001",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001"));
        var cause = draft(
                EventType.FUNDING,
                "Paradigm invested in Acme",
                "P002",
                new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002"));
        var proposition = new RelationClaimDraft(
                "M2",
                "M1",
                1,
                0,
                null,
                null,
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P002", "Paradigm invested in Acme")),
                true,
                "SUPPORTS");
        var extractor = new FakeEventExtractor(List.of(effect))
                .withCausalEndpointRecovery(List.of(effect, cause))
                .withPropositionPass(List.of(proposition));

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());

        assertThat(extractor.causalEndpointRecoveryCalls()).isEqualTo(1);
        assertThat(extractor.receivedCausalEndpointMentions()).containsExactly(effect);
        assertThat(extractor.receivedPropositionMentions()).containsExactly(effect, cause);
        assertThat(result.mentions())
                .extracting(EventMention::statement)
                .containsExactly("Bitcoin rose 5%", "Paradigm invested in Acme");
        assertThat(result.relationClaims()).singleElement().satisfies(claim -> {
            assertThat(claim.causeMentionIndex()).isEqualTo(1);
            assertThat(claim.effectMentionIndex()).isZero();
        });
        assertThat(result.modelCalls()).isEqualTo(3);
    }

    @Test
    void failedCausalEndpointRecoveryKeepsExistingMentionsAndIsAudited() {
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001")),
                draft(
                        EventType.FUNDING,
                        "Paradigm invested in Acme",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                        new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002")));
        var extractor =
                new FakeEventExtractor(mentions).failingCausalEndpointRecovery().withPropositionPass(List.of());

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());

        assertThat(result.mentions())
                .extracting(EventMention::statement)
                .containsExactly("Bitcoin rose 5%", "Paradigm invested in Acme");
        assertThat(result.modelCalls()).isEqualTo(3);
        assertThat(result.propositionFunnel().rejectionReasons()).containsEntry("CAUSAL_ENDPOINT_RECOVERY_FAILED", 1);
    }

    @Test
    void aFailedCoveragePassKeepsTheFirstMentionsAndIsAudited() {
        var bitcoin = draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P001",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001"));
        var extractor = new FakeEventExtractor(List.of(bitcoin)).failingCoveragePass();

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());

        assertThat(result.mentions()).extracting(EventMention::statement).containsExactly("Bitcoin rose 5%");
        assertThat(result.modelCalls()).isEqualTo(2);
        assertThat(result.propositionFunnel().rejectionReasons()).containsEntry("MENTION_COVERAGE_PASS_FAILED", 1);
    }

    @Test
    void aRequiredRoleRepairIsVisibleToThePropositionPass() {
        var content = "Buyer Alpha purchased Target Beta. Bitcoin rose 5%.";
        var article = new ArticleForExtraction(
                UUID.fromString("10000000-0000-0000-0000-000000000027"),
                "Deals",
                Instant.parse("2026-10-20T08:00:00Z"),
                "en",
                content);
        var acquisition = new EventMentionDraft(
                EventType.ACQUISITION,
                "Buyer Alpha purchased Target Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
        var market = draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P002",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P002"));
        var extractor = new FakeEventExtractor(
                        List.of(acquisition, market),
                        () -> List.of(new RequiredRolePatchDraft(
                                0,
                                List.of(
                                        new RequiredRoleArgumentDraft(
                                                EventArgumentRole.BUYER, "Buyer Alpha", "P001", "Buyer Alpha"),
                                        new RequiredRoleArgumentDraft(
                                                EventArgumentRole.TARGET, "Target Beta", "P001", "Target Beta")))))
                .withPropositionPass(List.of());

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article);

        assertThat(result.requiredRoleRepair().acceptedPatches()).isEqualTo(1);
        assertThat(extractor.receivedPropositionMentions()).hasSize(2);
        assertThat(extractor.receivedPropositionMentions().getFirst().arguments())
                .extracting(EventArgumentDraft::role)
                .contains(EventArgumentRole.BUYER, EventArgumentRole.TARGET);
    }

    @Test
    void aFailedPropositionPassKeepsTheFirstResultAndRecordsTheReason() {
        var mentions = List.of(
                draft(
                        EventType.MARKET_MOVEMENT,
                        "Bitcoin rose 5%",
                        "P001",
                        new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001")),
                draft(
                        EventType.FUNDING,
                        "Paradigm invested in Acme",
                        "P002",
                        new EventArgumentDraft(EventArgumentRole.INVESTOR, "Paradigm", "P002"),
                        new EventArgumentDraft(EventArgumentRole.RECIPIENT, "Acme", "P002")));
        var extractor = new FakeEventExtractor(mentions).failingPropositionPass();

        var result = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        extractor,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());

        assertThat(extractor.propositionCalls()).isEqualTo(1);
        assertThat(result.modelCalls()).isEqualTo(2);
        assertThat(result.mentions()).hasSize(2);
        assertThat(result.relationClaims()).isEmpty();
        assertThat(result.propositionFunnel().rejectionReasons()).containsEntry("PROPOSITION_PASS_FAILED", 1);
    }

    @Test
    void aFailedPropositionRepairKeepsTheFirstResultAndASuccessfulRepairRemembersTheTrigger() {
        var mentions = List.of(draft(
                EventType.MARKET_MOVEMENT,
                "Bitcoin rose 5%",
                "P001",
                new EventArgumentDraft(EventArgumentRole.ASSET, "Bitcoin", "P001")));
        var broken = List.of(new RelationClaimDraft(
                "E9",
                "E1",
                null,
                0,
                null,
                null,
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "Bitcoin rose 5%"))));
        var failing = new ScriptedRepair(mentions, broken, null, true);
        var kept = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        failing,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());
        assertThat(failing.extractCalls()).isEqualTo(1);
        assertThat(kept.modelCalls()).isEqualTo(1);
        assertThat(kept.mentions()).extracting(EventMention::statement).containsExactly("Bitcoin rose 5%");
        assertThat(kept.propositionFunnel().rejectionReasons()).containsEntry("UNKNOWN_MENTION_KEY", 1);

        var repairedClaims = List.of(new RelationClaimDraft(
                "E1",
                "E1",
                0,
                0,
                null,
                null,
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft("P001", "Bitcoin rose 5%")),
                true,
                "SUPPORTS"));
        var repairing = new ScriptedRepair(mentions, broken, repairedClaims, false);
        var repaired = new ExtractArticleEvents(
                        new ArticleSegmenter(),
                        repairing,
                        new EventMentionDraftConverter(new EventMentionValidator()),
                        true)
                .execute(article());
        assertThat(repaired.modelCalls()).isEqualTo(2);
        assertThat(repaired.mentions()).extracting(EventMention::statement).containsExactly("Bitcoin rose 5%");
        assertThat(repaired.propositionFunnel().rejectionReasons()).containsEntry("UNKNOWN_MENTION_KEY", 1);
    }

    private static final class ScriptedRepair implements EventExtractor {
        private final FakeEventExtractor fake;
        private final List<RelationClaimDraft> repairedClaims;
        private final boolean fail;

        private ScriptedRepair(
                List<EventMentionDraft> mentions,
                List<RelationClaimDraft> first,
                List<RelationClaimDraft> repairedClaims,
                boolean fail) {
            this.fake = new FakeEventExtractor(mentions).withClaims(first);
            this.repairedClaims = repairedClaims;
            this.fail = fail;
        }

        int extractCalls() {
            return fake.extractCalls();
        }

        @Override
        public EventExtractorMetadata metadata() {
            return fake.metadata();
        }

        @Override
        public ExtractedArticleDraft extract(ArticleForExtraction article, List<ArticleSegment> segments) {
            if (fake.extractCalls() > 0 && fail) {
                throw new EventExtractionCallException(new IllegalStateException("repair provider failed"));
            }
            var first = fake.extract(article, segments);
            if (fake.extractCalls() == 1 || repairedClaims == null) return first;
            return new ExtractedArticleDraft(first.mentions(), repairedClaims, first.usage());
        }

        @Override
        public List<RequiredRolePatchDraft> repairRequiredRoles(
                ArticleForExtraction article,
                List<ArticleSegment> segments,
                List<EventMentionDraft> extracted,
                List<RequiredRoleRepairRequest> requests) {
            return fake.repairRequiredRoles(article, segments, extracted, requests);
        }
    }

    private static RelationClaimDraft claim(String causeKey, String effectKey, int cause, int effect, String quote) {
        return new RelationClaimDraft(
                causeKey,
                effectKey,
                cause,
                effect,
                "IMPLIED",
                "after",
                "AUTHOR",
                null,
                false,
                false,
                null,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(cause == 2 ? "P002" : "P001", quote)));
    }

    private static RelationClaimDraft proposition(
            int cause, int effect, String segment, String quote, String mechanism) {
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
                mechanism,
                List.of(new RelationClaimDraft.RelationClaimEvidenceDraft(segment, quote)),
                true,
                "SUPPORTS");
    }

    private static EventMentionDraft draft(
            EventType type, String statement, String segmentId, EventArgumentDraft... arguments) {
        return new EventMentionDraft(
                type,
                statement,
                EventModality.OCCURRED,
                null,
                List.of(arguments),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft(segmentId)));
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                UUID.fromString("10000000-0000-0000-0000-000000000026"),
                "Markets and deals",
                Instant.parse("2026-10-20T08:00:00Z"),
                "en",
                CONTENT);
    }
}
