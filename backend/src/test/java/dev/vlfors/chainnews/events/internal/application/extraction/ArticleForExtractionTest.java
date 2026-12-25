package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class ArticleForExtractionTest {

    private static final UUID ARTICLE_ID = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private static final Instant PUBLISHED_AT = Instant.parse("2026-10-15T08:00:00Z");

    @Test
    void normalizesLanguageWithoutChangingContent() {
        var content = "  Acme acquired Beta.\n";

        var article = article(ARTICLE_ID, "Acme news", PUBLISHED_AT, " EN-US ", content);

        assertThat(article.language()).isEqualTo("en-us");
        assertThat(article.content()).isEqualTo(content);
    }

    @Test
    void producesTheSameHashForTheSameContent() {
        var first = article(ARTICLE_ID, "First title", PUBLISHED_AT, "en", "Acme acquired Beta.");
        var second = article(
                UUID.fromString("10000000-0000-0000-0000-000000000005"),
                "Different title",
                PUBLISHED_AT.plusSeconds(60),
                "ru",
                "Acme acquired Beta.");

        assertThat(first.contentHash()).isEqualTo(second.contentHash());
    }

    @Test
    void producesADifferentHashWhenContentChanges() {
        var original = article(ARTICLE_ID, "Acme news", PUBLISHED_AT, "en", "Acme acquired Beta.");
        var changed = article(ARTICLE_ID, "Acme news", PUBLISHED_AT, "en", "Acme acquired Beta!");

        assertThat(original.contentHash()).isNotEqualTo(changed.contentHash());
    }

    @Test
    void rejectsMissingArticleId() {
        assertThatNullPointerException()
                .isThrownBy(() -> article(null, "Acme news", PUBLISHED_AT, "en", "Acme acquired Beta."))
                .withMessage("articleId must not be null");
    }

    @Test
    void rejectsBlankTitle() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> article(ARTICLE_ID, " ", PUBLISHED_AT, "en", "Acme acquired Beta."))
                .withMessage("title must not be blank");
    }

    @Test
    void rejectsMissingPublicationTime() {
        assertThatNullPointerException()
                .isThrownBy(() -> article(ARTICLE_ID, "Acme news", null, "en", "Acme acquired Beta."))
                .withMessage("publishedAt must not be null");
    }

    @Test
    void rejectsBlankLanguage() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> article(ARTICLE_ID, "Acme news", PUBLISHED_AT, " ", "Acme acquired Beta."))
                .withMessage("language must not be blank");
    }

    @Test
    void rejectsBlankContent() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> article(ARTICLE_ID, "Acme news", PUBLISHED_AT, "en", " \n "))
                .withMessage("content must not be blank");
    }

    private static ArticleForExtraction article(
            UUID articleId, String title, Instant publishedAt, String language, String content) {
        return new ArticleForExtraction(articleId, title, publishedAt, language, content);
    }
}
