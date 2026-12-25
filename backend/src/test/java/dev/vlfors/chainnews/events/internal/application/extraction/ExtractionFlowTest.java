package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionFlowTest {

    private static final UUID ARTICLE_ID = UUID.fromString("10000000-0000-0000-0000-000000000003");

    @Test
    void segmentsExtractsValidatesAndRecordsRunVersions() {
        var first = mention(EventType.ACQUISITION, "Acme acquired Beta", EventModality.OCCURRED, "P001");
        var second = mention(
                EventType.REGULATORY_INVESTIGATION,
                "The regulator is investigating Acme",
                EventModality.ONGOING,
                "P002");
        var extractor = new FakeEventExtractor(List.of(first, second), List::of);
        var useCase = useCase(extractor);
        var article = article();

        var result = useCase.execute(article);

        assertThat(result.articleId()).isEqualTo(ARTICLE_ID);
        assertThat(result.contentHash()).isEqualTo(article.contentHash());
        assertThat(result.segmenterVersion()).isEqualTo(ArticleSegmenter.VERSION);
        assertThat(result.extractorVersion()).isEqualTo(FakeEventExtractor.VERSION);
        assertThat(result.promptVersion()).isEqualTo(FakeEventExtractor.PROMPT_VERSION);
        assertThat(result.schemaVersion()).isEqualTo(FakeEventExtractor.SCHEMA_VERSION);
        assertThat(result.model()).isEqualTo(FakeEventExtractor.MODEL);
        assertThat(result.segments()).extracting(ArticleSegment::id).containsExactly("P001", "P002");
        assertThat(result.mentions())
                .extracting(EventMention::statement)
                .containsExactly(first.statement(), second.statement());
        assertThat(result.mentions()).allSatisfy(mention -> {
            assertThat(mention.articleId()).isEqualTo(article.articleId());
            assertThat(mention.contentHash()).isEqualTo(article.contentHash());
        });
        assertThat(result.mentions().getFirst().evidence().getFirst()).satisfies(reference -> {
            assertThat(reference.startOffset()).isZero();
            assertThat(reference.endOffset()).isEqualTo(19);
            assertThat(reference.text()).isEqualTo("Acme acquired Beta.");
        });
        assertThat(extractor.receivedArticle()).isSameAs(article);
        assertThat(extractor.receivedSegments()).containsExactlyElementsOf(result.segments());
        assertThat(result.requiredRoleRepair().repairVersion()).isEqualTo(FakeEventExtractor.REPAIR_VERSION);
        assertThat(result.requiredRoleRepair().status()).isEqualTo(RequiredRoleRepairStatus.NO_EVIDENCE);
    }

    @Test
    void treatsAnEmptyExtractionAsAValidResult() {
        var extractor = new FakeEventExtractor(List.of());
        var result = useCase(extractor).execute(article());

        assertThat(result.segments()).hasSize(2);
        assertThat(result.mentions()).isEmpty();
        assertThat(extractor.extractCalls()).isEqualTo(1);
        assertThat(result.modelCalls()).isEqualTo(1);
    }

    @Test
    void boundedRecoveryKeepsAFirstSeenEventOmittedByTheInitialPass() {
        var recovered = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(
                        new EventArgumentDraft(EventArgumentRole.BUYER, "Acme", "P001"),
                        new EventArgumentDraft(EventArgumentRole.TARGET, "Beta", "P001")),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
        var extractor = new FakeEventExtractor(List.of()).withEmptyRecovery(List.of(recovered));

        var result = useCase(extractor).execute(article());

        assertThat(result.mentions())
                .singleElement()
                .satisfies(mention -> assertThat(mention.statement()).isEqualTo("Acme acquired Beta"));
        assertThat(extractor.extractCalls()).isEqualTo(2);
        assertThat(result.modelCalls()).isEqualTo(2);
    }

    @Test
    void unifiedCoverageAuditCanRecoverAnEmptyFirstPass() {
        var recovered = new EventMentionDraft(
                null,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")),
                "BUSINESS_PURCHASE");
        var extractor = new FakeEventExtractor(List.of()).withCoveragePass(List.of(recovered));

        var result = useCase(extractor).execute(article());

        assertThat(extractor.coverageCalls()).isEqualTo(1);
        assertThat(extractor.extractCalls()).isEqualTo(1);
        assertThat(result.modelCalls()).isEqualTo(2);
        assertThat(result.mentions())
                .singleElement()
                .extracting(EventMention::statement)
                .isEqualTo("Acme acquired Beta");
        assertThat(result.coverageAudit().status()).isEqualTo(CoverageAudit.Status.INVALID);
    }

    @Test
    void doesNotReplaceUnknownEventTimeWithArticlePublicationTime() {
        var mention = mention(EventType.ACQUISITION, "Acme acquired Beta", EventModality.OCCURRED, "P001");

        var result = useCase(new FakeEventExtractor(List.of(mention), List::of)).execute(article());

        assertThat(result.mentions()).singleElement().satisfies(extracted -> {
            assertThat(extracted.time().kind()).isEqualTo(EventTimeKind.UNKNOWN);
            assertThat(extracted.time().granularity()).isEqualTo(TimeGranularity.UNKNOWN);
            assertThat(extracted.time().start()).isNull();
            assertThat(extracted.time().end()).isNull();
        });
    }

    @Test
    void rejectsAMentionWithoutEvidence() {
        var invalidMention = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of());
        var useCase = useCase(new FakeEventExtractor(List.of(invalidMention)));

        var result = useCase.execute(article());

        assertThat(result.mentions()).isEmpty();
        assertThat(result.rejectedMentions())
                .singleElement()
                .satisfies(rejected -> assertThat(rejected.reason()).isEqualTo("evidence must not be empty"));
    }

    @Test
    void rejectsAMentionWithAnUnknownSegmentReference() {
        var invalidMention = mention(EventType.ACQUISITION, "Acme acquired Beta", EventModality.OCCURRED, "P999");
        var useCase = useCase(new FakeEventExtractor(List.of(invalidMention)));

        var result = useCase.execute(article());

        assertThat(result.mentions()).isEmpty();
        assertThat(result.rejectedMentions())
                .singleElement()
                .satisfies(rejected -> assertThat(rejected.reason()).isEqualTo("unknown evidence segmentId: P999"));
    }

    private static ExtractArticleEvents useCase(FakeEventExtractor extractor) {
        return new ExtractArticleEvents(
                new ArticleSegmenter(), extractor, new EventMentionDraftConverter(new EventMentionValidator()));
    }

    private static EventMentionDraft mention(
            EventType type, String statement, EventModality modality, String segmentId) {
        return new EventMentionDraft(
                type,
                statement,
                modality,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft(segmentId)));
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                ARTICLE_ID,
                "Acme and the regulator",
                Instant.parse("2026-10-15T08:00:00Z"),
                "en",
                "Acme acquired Beta. The regulator is investigating Acme.");
    }
}
