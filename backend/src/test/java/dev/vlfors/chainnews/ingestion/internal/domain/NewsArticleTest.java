package dev.vlfors.chainnews.ingestion.internal.domain;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class NewsArticleTest {

    @Test
    void longPublisherIsTruncatedToTheColumnLimitWithoutSplittingCharacters() {
        var publisher = "a".repeat(254) + "😀😀";

        var article = article("id", publisher, "en");

        assertThat(article.publisher().codePointCount(0, article.publisher().length()))
                .isEqualTo(NewsArticle.MAX_PUBLISHER_LENGTH);
        assertThat(article.publisher()).endsWith("a😀");
    }

    @Test
    void identifierAndLanguageBeyondTheColumnLimitAreRejectedNotTruncated() {
        assertThat(article("x".repeat(512), "Reuters", "en").providerExternalId())
                .hasSize(512);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> article("x".repeat(513), "Reuters", "en"))
                .withMessageContaining("providerExternalId exceeds 512");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> article("id", "Reuters", "x".repeat(17)))
                .withMessageContaining("language exceeds 16");
    }

    private static NewsArticle article(String providerExternalId, String publisher, String language) {
        return new NewsArticle(
                providerExternalId,
                URI.create("https://publisher.test/a"),
                URI.create("https://publisher.test/a"),
                "Title",
                publisher,
                Instant.parse("2026-11-01T00:00:00Z"),
                "Content",
                language);
    }
}
