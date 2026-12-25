package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.EventExtractionCallException;
import dev.vlfors.chainnews.events.internal.application.port.EventExtractionResponseException;
import dev.vlfors.chainnews.events.internal.application.port.ModelTokenUsage;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ASSET;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.INVESTOR;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.ORGANIZATION;
import static dev.vlfors.chainnews.events.internal.application.extraction.EventArgumentRole.RECIPIENT;
import static dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairStatus.APPLIED;
import static dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairStatus.INVALID_RESPONSE;
import static dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairStatus.NOT_REQUIRED;
import static dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairStatus.NO_EVIDENCE;
import static dev.vlfors.chainnews.events.internal.application.extraction.RequiredRoleRepairStatus.PROVIDER_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

class RequiredRoleRepairFlowTest {

    private static final String CONTENT = "Bitcoin rose 5% on Monday. Paradigm invested in Acme. "
            + "Acme and Beta agreed to merge. Acme said Acme will grow.";

    @Test
    void completeMentionDoesNotCallRepair() {
        var extractor =
                new FakeEventExtractor(List.of(marketMovement(new EventArgumentDraft(ASSET, "Bitcoin", "P001"))));

        var result = useCase(extractor).execute(article());

        assertThat(extractor.repairCalls()).isZero();
        assertThat(result.requiredRoleRepair().status()).isEqualTo(NOT_REQUIRED);
        assertThat(result.requiredRoleRepair().providerCalls()).isZero();
    }

    @Test
    void tokenUsageOfTheExtractionAndTheRepairCallIsSummedWithTheCallCount() {
        var extractor = new FakeEventExtractor(
                        List.of(marketMovement()),
                        () -> List.of(patch(0, argument(ASSET, "Bitcoin", "P001", "Bitcoin rose 5%"))))
                .withUsage(new ModelTokenUsage(1000, 200, 300), new ModelTokenUsage(400, 50, null));

        var result = useCase(extractor).execute(article());

        assertThat(result.modelCalls()).isEqualTo(2);
        assertThat(result.tokenUsage()).isEqualTo(new ModelTokenUsage(1400, 250, 300));
    }

    @Test
    void missingAssetIsRepairedWithExactEvidence() {
        var movement = marketMovement();
        var original = new EventMentionDraft(
                movement.type(),
                movement.statement(),
                movement.modality(),
                movement.trigger(),
                movement.arguments(),
                movement.time(),
                movement.evidence(),
                "BITCOIN_REBOUND");
        var extractor = new FakeEventExtractor(
                List.of(original), () -> List.of(patch(0, argument(ASSET, "Bitcoin", "P001", "Bitcoin rose 5%"))));

        var result = useCase(extractor).execute(article());

        assertThat(extractor.repairCalls()).isEqualTo(1);
        assertThat(extractor.receivedRepairRequests()).singleElement().satisfies(request -> {
            assertThat(request.mentionIndex()).isZero();
            assertThat(request.gaps().requestedRoles()).containsExactly(ASSET);
        });
        var repair = result.requiredRoleRepair();
        assertThat(repair.status()).isEqualTo(APPLIED);
        assertThat(repair.providerCalls()).isEqualTo(1);
        assertThat(repair.acceptedPatches()).isEqualTo(1);
        assertThat(repair.rejectedPatches()).isZero();
        assertThat(repair.mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.status()).isEqualTo(APPLIED);
            assertThat(mention.acceptedArguments()).isEqualTo(1);
            assertThat(mention.remaining().complete()).isTrue();
        });
        var mention = result.mentions().getFirst();
        assertThat(mention.arguments()).singleElement().satisfies(argument -> {
            assertThat(argument.role()).isEqualTo(ASSET);
            assertThat(argument.value()).isEqualTo("Bitcoin");
            assertThat(argument.evidence().text()).contains("Bitcoin rose 5%");
        });
        assertThat(mention.type()).isEqualTo(original.type());
        assertThat(mention.rawTypeLabel()).isEqualTo(original.rawTypeLabel());
        assertThat(mention.statement()).isEqualTo(original.statement());
        assertThat(mention.modality()).isEqualTo(original.modality());
        assertThat(mention.time().kind()).isEqualTo(original.time().kind());
    }

    @Test
    void missingRecipientRequestsOnlyThatRoleAndKeepsOriginalArguments() {
        var investor = new EventArgumentDraft(INVESTOR, "Paradigm", "P002");
        var extractor = new FakeEventExtractor(
                List.of(funding(investor)),
                () -> List.of(patch(0, argument(RECIPIENT, "Acme", "P002", "invested in Acme"))));

        var result = useCase(extractor).execute(article());

        assertThat(extractor.receivedRepairRequests())
                .singleElement()
                .satisfies(
                        request -> assertThat(request.gaps().requestedRoles()).containsExactly(RECIPIENT));
        assertThat(result.mentions().getFirst().arguments())
                .extracting(EventArgument::role, EventArgument::value)
                .containsExactly(Tuple.tuple(INVESTOR, "Paradigm"), Tuple.tuple(RECIPIENT, "Acme"));
    }

    @Test
    void rejectsArgumentWithoutExactEvidenceAndKeepsOriginalResult() {
        var extractor = new FakeEventExtractor(
                List.of(marketMovement()),
                () -> List.of(patch(0, argument(ASSET, "Bitcoin", "P001", "Bitcoin surged"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().status()).isEqualTo(INVALID_RESPONSE);
        assertThat(result.requiredRoleRepair().rejectedPatches()).isEqualTo(1);
        assertThat(result.requiredRoleRepair().mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.status()).isEqualTo(INVALID_RESPONSE);
            assertThat(mention.rejectionReason()).contains("does not occur verbatim");
            assertThat(mention.remaining().requestedRoles()).containsExactly(ASSET);
        });
        assertThat(result.mentions().getFirst().arguments()).isEmpty();
    }

    @Test
    void rejectsValueThatIsNotInsideItsQuote() {
        var extractor = new FakeEventExtractor(
                List.of(marketMovement()), () -> List.of(patch(0, argument(ASSET, "Ether", "P001", "Bitcoin rose"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().mentions().getFirst().rejectionReason())
                .isEqualTo("argument value does not occur in its quote");
        assertThat(result.mentions().getFirst().arguments()).isEmpty();
    }

    @Test
    void rejectsAmbiguousQuote() {
        var extractor = new FakeEventExtractor(
                List.of(merger(new EventArgumentDraft(ORGANIZATION, "Beta", "P003"))),
                () -> List.of(patch(0, argument(ORGANIZATION, "Acme", "P004", "Acme"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().mentions().getFirst().rejectionReason())
                .isEqualTo("quote is ambiguous in P004");
    }

    @Test
    void rejectsRoleThatWasNotRequested() {
        var extractor = new FakeEventExtractor(
                List.of(funding(new EventArgumentDraft(INVESTOR, "Paradigm", "P002"))),
                () -> List.of(patch(
                        0,
                        argument(RECIPIENT, "Acme", "P002", "invested in Acme"),
                        argument(INVESTOR, "Beta", "P003", "Acme and Beta"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().status()).isEqualTo(INVALID_RESPONSE);
        assertThat(result.requiredRoleRepair().mentions().getFirst().rejectionReason())
                .isEqualTo("role INVESTOR was not requested");
        assertThat(result.mentions().getFirst().arguments())
                .extracting(EventArgument::role)
                .containsExactly(INVESTOR);
    }

    @Test
    void rejectsPatchForMentionThatWasNotRequested() {
        var extractor = new FakeEventExtractor(
                List.of(marketMovement(new EventArgumentDraft(ASSET, "Bitcoin", "P001")), marketMovement()),
                () -> List.of(patch(0, argument(ASSET, "Bitcoin", "P001", "Bitcoin rose"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().status()).isEqualTo(INVALID_RESPONSE);
        assertThat(result.requiredRoleRepair().rejectedPatches()).isEqualTo(1);
        assertThat(result.requiredRoleRepair().mentions()).singleElement().satisfies(mention -> {
            assertThat(mention.mentionIndex()).isEqualTo(1);
            assertThat(mention.status()).isEqualTo(NO_EVIDENCE);
        });
    }

    @Test
    void duplicateOrganizationDoesNotCloseMergerCardinality() {
        var extractor = new FakeEventExtractor(
                List.of(merger(new EventArgumentDraft(ORGANIZATION, "Beta", "P003"))),
                () -> List.of(patch(0, argument(ORGANIZATION, "Beta", "P003", "Beta agreed"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().mentions().getFirst().rejectionReason())
                .isEqualTo("argument duplicates an existing ORGANIZATION");
    }

    @Test
    void secondOrganizationClosesMergerCardinality() {
        var extractor = new FakeEventExtractor(
                List.of(merger(new EventArgumentDraft(ORGANIZATION, "Beta", "P003"))),
                () -> List.of(patch(0, argument(ORGANIZATION, "Acme", "P003", "Acme and Beta"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().mentions().getFirst().remaining().complete())
                .isTrue();
    }

    @Test
    void emptyRepairResponseIsRecordedAsNoEvidence() {
        var extractor = new FakeEventExtractor(List.of(marketMovement()), List::of);

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().status()).isEqualTo(NO_EVIDENCE);
        assertThat(result.mentions()).hasSize(1);
    }

    @Test
    void providerFailureKeepsTheValidatedExtraction() {
        var extractor = new FakeEventExtractor(List.of(marketMovement()), () -> {
            throw new EventExtractionCallException(new SocketTimeoutException("Authorization: Bearer secret"));
        });

        var result = useCase(extractor).execute(article());

        var repair = result.requiredRoleRepair();
        assertThat(repair.status()).isEqualTo(PROVIDER_FAILED);
        assertThat(repair.error())
                .isEqualTo("provider call failed: SocketTimeoutException")
                .doesNotContain("secret");
        assertThat(repair.mentions())
                .singleElement()
                .extracting(RequiredRoleRepairMentionResult::status)
                .isEqualTo(PROVIDER_FAILED);
        assertThat(result.mentions()).hasSize(1);
    }

    @Test
    void invalidRepairResponseKeepsTheValidatedExtraction() {
        var extractor = new FakeEventExtractor(List.of(marketMovement()), () -> {
            throw new EventExtractionResponseException("schema violation") {};
        });

        var result = useCase(extractor).execute(article());

        assertThat(result.requiredRoleRepair().status()).isEqualTo(INVALID_RESPONSE);
        assertThat(result.requiredRoleRepair().error()).isEqualTo("schema violation");
        assertThat(result.mentions()).hasSize(1);
    }

    @Test
    void repairsAllIncompleteMentionsWithOneCall() {
        var extractor = new FakeEventExtractor(List.of(marketMovement(), funding(), merger()), List::of);

        var result = useCase(extractor).execute(article());

        assertThat(extractor.repairCalls()).isEqualTo(1);
        assertThat(extractor.receivedRepairRequests())
                .extracting(RequiredRoleRepairRequest::mentionIndex)
                .containsExactly(0, 1, 2);
        assertThat(result.requiredRoleRepair().providerCalls()).isEqualTo(1);
    }

    @Test
    void invalidMentionIsRejectedWithoutDiscardingValidMentions() {
        var extractor = new FakeEventExtractor(List.of(
                marketMovement(new EventArgumentDraft(ASSET, "Bitcoin", "P001")),
                marketMovement(new EventArgumentDraft(ASSET, "Ether", "P001"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.mentions())
                .singleElement()
                .satisfies(mention ->
                        assertThat(mention.arguments().getFirst().value()).isEqualTo("Bitcoin"));
        assertThat(result.rejectedMentions()).singleElement().satisfies(rejected -> {
            assertThat(rejected.draftIndex()).isEqualTo(1);
            assertThat(rejected.type()).isEqualTo(EventType.MARKET_MOVEMENT);
            assertThat(rejected.reason()).contains("must occur verbatim in segment P001");
        });
    }

    @Test
    void articleWithOnlyInvalidMentionsYieldsAnAuditedEmptyResult() {
        var extractor = new FakeEventExtractor(List.of(
                marketMovement(new EventArgumentDraft(ASSET, "Ether", "P001")),
                funding(new EventArgumentDraft(INVESTOR, "Sequoia", "P002"))));

        var result = useCase(extractor).execute(article());

        assertThat(result.mentions()).isEmpty();
        assertThat(result.rejectedMentions())
                .extracting(RejectedEventMention::draftIndex)
                .containsExactly(0, 1);
        assertThat(extractor.repairCalls()).isZero();
    }

    @Test
    void rejectedMentionIsNotSentToRepair() {
        var extractor = new FakeEventExtractor(
                List.of(marketMovement(), funding(new EventArgumentDraft(INVESTOR, "Sequoia", "P002"))),
                () -> List.of(patch(0, argument(ASSET, "Bitcoin", "P001", "Bitcoin rose 5%"))));

        var result = useCase(extractor).execute(article());

        assertThat(extractor.receivedRepairRequests())
                .extracting(RequiredRoleRepairRequest::mentionIndex)
                .containsExactly(0);
        assertThat(result.requiredRoleRepair().status()).isEqualTo(APPLIED);
        assertThat(result.mentions())
                .singleElement()
                .satisfies(mention -> assertThat(mention.type()).isEqualTo(EventType.MARKET_MOVEMENT));
        assertThat(result.rejectedMentions())
                .singleElement()
                .satisfies(rejected -> assertThat(rejected.draftIndex()).isEqualTo(1));
    }

    @Test
    void validArticleHasNoRejectedMentions() {
        var extractor =
                new FakeEventExtractor(List.of(marketMovement(new EventArgumentDraft(ASSET, "Bitcoin", "P001"))));

        assertThat(useCase(extractor).execute(article()).rejectedMentions()).isEmpty();
    }

    private static ExtractArticleEvents useCase(FakeEventExtractor extractor) {
        return new ExtractArticleEvents(
                new ArticleSegmenter(), extractor, new EventMentionDraftConverter(new EventMentionValidator()));
    }

    private static EventMentionDraft marketMovement(EventArgumentDraft... arguments) {
        return draft(EventType.MARKET_MOVEMENT, "Bitcoin rose 5%", "P001", arguments);
    }

    private static EventMentionDraft funding(EventArgumentDraft... arguments) {
        return draft(EventType.FUNDING, "Paradigm invested in Acme", "P002", arguments);
    }

    private static EventMentionDraft merger(EventArgumentDraft... arguments) {
        return draft(EventType.MERGER, "Acme and Beta agreed to merge", "P003", arguments);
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

    private static RequiredRolePatchDraft patch(int mentionIndex, RequiredRoleArgumentDraft... arguments) {
        return new RequiredRolePatchDraft(mentionIndex, List.of(arguments));
    }

    private static RequiredRoleArgumentDraft argument(
            EventArgumentRole role, String value, String segmentId, String quote) {
        return new RequiredRoleArgumentDraft(role, value, segmentId, quote);
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                UUID.fromString("10000000-0000-0000-0000-000000000017"),
                "Markets and deals",
                Instant.parse("2026-10-20T08:00:00Z"),
                "en",
                CONTENT);
    }
}
