package dev.vlfors.chainnews.events.internal.application.extraction;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static dev.vlfors.chainnews.events.internal.application.extraction.EventMentionTestFixtures.validMention;
import static org.assertj.core.api.Assertions.assertThat;

class FakeEventExtractorTest {

    @Test
    void returnsTheScriptedScenarioWithoutExternalWork() {
        var mention = validMention(EventModality.OCCURRED);
        var extractor = new FakeEventExtractor(List.of(mention));
        var article = article();
        var segments = new ArticleSegmenter().segment(article);

        var result = extractor.extract(article, segments);

        assertThat(result.mentions()).containsExactly(mention);
        assertThat(result.relationClaims()).isEmpty();
        assertThat(extractor.receivedArticle()).isSameAs(article);
        assertThat(extractor.receivedSegments()).containsExactlyElementsOf(segments);
    }

    @Test
    void representsAnArticleWithoutEventsAsAnEmptyScenario() {
        var extractor = new FakeEventExtractor(List.of());

        assertThat(extractor
                        .extract(article(), List.of(new ArticleSegment("P001", 0, 8, "No event")))
                        .mentions())
                .isEmpty();
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                UUID.fromString("10000000-0000-0000-0000-000000000002"),
                "Acme news",
                Instant.parse("2026-10-15T08:00:00Z"),
                "en",
                "Acme acquired Beta.");
    }
}
