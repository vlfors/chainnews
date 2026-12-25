package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.groups.Tuple.tuple;

class ArticleSegmenterTest {

    private static final UUID ARTICLE_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");

    private final ArticleSegmenter segmenter = new ArticleSegmenter();

    @Test
    void createsNumberedSentenceSegmentsWithExactSourceOffsets() {
        var content = "  Acme acquired Beta.\nThe regulator is investigating it.  ";

        var segments = segmenter.segment(article("en", content));

        assertThat(segments).extracting(ArticleSegment::id).containsExactly("P001", "P002");
        assertThat(segments)
                .extracting(ArticleSegment::text)
                .containsExactly("Acme acquired Beta.", "The regulator is investigating it.");
        assertThat(segments)
                .allSatisfy(segment -> assertThat(content.substring(segment.startOffset(), segment.endOffset()))
                        .isEqualTo(segment.text()));
    }

    @Test
    void usesTheArticleLanguageForSentenceBoundaries() {
        var content = "The company acquired a startup. The deal closed.";

        var segments = segmenter.segment(article("ru", content));

        assertThat(segments)
                .extracting(ArticleSegment::text)
                .containsExactly("The company acquired a startup.", "The deal closed.");
    }

    @Test
    void usesUtf16CodeUnitOffsetsForSupplementaryCharacters() {
        var firstSentence = "🚀 Acme launched.";
        var secondSentence = "Beta followed.";
        var content = firstSentence + " " + secondSentence;

        var segments = segmenter.segment(article("en", content));

        assertThat(firstSentence.codePointCount(0, firstSentence.length())).isLessThan(firstSentence.length());
        assertThat(segments)
                .extracting(ArticleSegment::startOffset, ArticleSegment::endOffset, ArticleSegment::text)
                .containsExactly(
                        tuple(0, firstSentence.length(), firstSentence),
                        tuple(firstSentence.length() + 1, content.length(), secondSentence));
    }

    @Test
    void rejectsMissingArticle() {
        assertThatNullPointerException()
                .isThrownBy(() -> segmenter.segment(null))
                .withMessage("article must not be null");
    }

    @Test
    void preservesContentAndCalculatesItsStableHash() {
        var article = article("EN", "abc");

        assertThat(article.language()).isEqualTo("en");
        assertThat(article.content()).isEqualTo("abc");
        assertThat(article.contentHash()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void preservesArticleContentVerbatim() {
        var content = "  First sentence.\nSecond sentence.  ";

        var article = article("en", content);

        assertThat(article.content()).isEqualTo(content);
    }

    private static ArticleForExtraction article(String language, String content) {
        return new ArticleForExtraction(
                ARTICLE_ID, "Acme news", Instant.parse("2026-10-15T08:00:00Z"), language, content);
    }
}
