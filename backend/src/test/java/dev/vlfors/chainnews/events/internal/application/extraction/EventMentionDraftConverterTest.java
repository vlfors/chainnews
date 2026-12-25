package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventMentionDraftConverterTest {

    private static final UUID ARTICLE_ID = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private final EventMentionDraftConverter converter = new EventMentionDraftConverter(new EventMentionValidator());

    @Test
    void convertsAValidatedDraftToAnArticleBoundMention() {
        var article = article();
        var segments = new ArticleSegmenter().segment(article);
        var draft = new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                new TriggerDraft("acquired", "P001"),
                List.of(
                        new EventArgumentDraft(EventArgumentRole.BUYER, "Acme", "P001"),
                        new EventArgumentDraft(EventArgumentRole.TARGET, "Beta", "P001")),
                new MentionedTimeDraft("Monday", EventTimeKind.EXACT, TimeGranularity.DAY, "2026-10-12", null, "P001"),
                List.of(new EvidenceReferenceDraft("P001")));

        var result = converter.convert(article, segments, draft);

        assertThat(result.articleId()).isEqualTo(ARTICLE_ID);
        assertThat(result.contentHash()).isEqualTo(article.contentHash());
        assertThat(result.type()).isEqualTo(EventType.ACQUISITION);
        assertThat(result.statement()).isEqualTo("Acme acquired Beta");
        assertThat(result.modality()).isEqualTo(EventModality.OCCURRED);
        assertThat(result.evidence()).singleElement().satisfies(reference -> {
            assertThat(reference.articleId()).isEqualTo(ARTICLE_ID);
            assertThat(reference.contentHash()).isEqualTo(article.contentHash());
            assertThat(reference.startOffset()).isZero();
            assertThat(reference.endOffset()).isEqualTo(29);
            assertThat(reference.text()).isEqualTo("Acme acquired Beta on Monday.");
        });
        var evidence = result.evidence().getFirst();
        assertThat(result.trigger().text()).isEqualTo("acquired");
        assertThat(result.trigger().evidence()).isSameAs(evidence);
        assertThat(result.arguments())
                .extracting(EventArgument::role)
                .containsExactly(EventArgumentRole.BUYER, EventArgumentRole.TARGET);
        assertThat(result.arguments())
                .allSatisfy(argument -> assertThat(argument.evidence()).isSameAs(evidence));
        assertThat(result.time().expression()).isEqualTo("Monday");
        assertThat(result.time().start()).isEqualTo("2026-10-12");
        assertThat(result.time().evidence()).isSameAs(evidence);
    }

    @Test
    void preservesUnknownTimeWithoutUsingPublicationDate() {
        var article = article();
        var result = converter.convert(article, new ArticleSegmenter().segment(article), minimalDraft());

        assertThat(result.time()).isEqualTo(MentionedTime.unknown());
        assertThat(result.time().evidence()).isNull();
    }

    @Test
    void preservesAnUnmappedRawRoleWithItsEvidence() {
        var article = article();
        var result = converter.convert(
                article,
                new ArticleSegmenter().segment(article),
                new EventMentionDraft(
                        EventType.ACQUISITION,
                        "Acme acquired Beta",
                        EventModality.OCCURRED,
                        null,
                        List.of(new EventArgumentDraft(null, "Acme", "P001", "INITIATOR")),
                        MentionedTimeDraft.unknown(),
                        List.of(new EvidenceReferenceDraft("P001"))));

        assertThat(result.arguments()).singleElement().satisfies(argument -> {
            assertThat(argument.role()).isNull();
            assertThat(argument.rawRoleLabel()).isEqualTo("INITIATOR");
            assertThat(argument.evidence()).isSameAs(result.evidence().getFirst());
        });
    }

    @Test
    void rejectsASegmentThatIsNotAnchoredAtItsOffsets() {
        var article = article();
        var shiftedSegment = new ArticleSegment("P001", 0, 28, "Xcme acquired Beta on Monday");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> converter.convert(article, List.of(shiftedSegment), minimalDraft()))
                .withMessage("segment P001 does not match article content at its offsets");
    }

    @Test
    void rejectsASegmentBeyondArticleContent() {
        var article = article();
        var oversizedSegment =
                new ArticleSegment("P001", 0, article.content().length() + 1, "Acme acquired Beta on Monday.!");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> converter.convert(article, List.of(oversizedSegment), minimalDraft()))
                .withMessage("segment P001 exceeds article content");
    }

    @Test
    void returnsImmutableMentionCollections() {
        var article = article();
        var result = converter.convert(article, new ArticleSegmenter().segment(article), minimalDraft());

        assertThat(result.arguments()).isUnmodifiable();
        assertThat(result.evidence()).isUnmodifiable();
    }

    private static EventMentionDraft minimalDraft() {
        return new EventMentionDraft(
                EventType.ACQUISITION,
                "Acme acquired Beta",
                EventModality.OCCURRED,
                null,
                List.of(),
                MentionedTimeDraft.unknown(),
                List.of(new EvidenceReferenceDraft("P001")));
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                ARTICLE_ID,
                "Acquisition",
                Instant.parse("2026-10-15T08:00:00Z"),
                "en",
                "Acme acquired Beta on Monday.");
    }
}
