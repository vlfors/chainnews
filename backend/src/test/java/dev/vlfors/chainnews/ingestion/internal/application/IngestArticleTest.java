package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.event.NewsReceived;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveResult;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleStore;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsArticle;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class IngestArticleTest {

    private static final Instant NOW = Instant.parse("2026-10-09T12:00:00Z");
    private static final UUID RUN_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID SOURCE_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID CORRELATION_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID ARTICLE_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @Test
    void appendsNewsReceivedForANewArticle() {
        var events = new ArrayList<NewsReceived>();
        var ingestedCount = new AtomicInteger();
        var ingestArticle = useCase(ArticleSaveOutcome.STORED, events, ingestedCount);
        var article = article();

        var outcome = ingestArticle.execute(SOURCE_ID, RUN_ID, CORRELATION_ID, FetchedArticle.withoutPayload(article));

        assertThat(outcome).isEqualTo(ArticleSaveOutcome.STORED);
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.eventId()).isNotNull();
            assertThat(event.correlationId()).isEqualTo(CORRELATION_ID);
            assertThat(event.causationId()).isNull();
            assertThat(event.timestamp()).isEqualTo(NOW);
            assertThat(event.schemaVersion()).isEqualTo(1);
            assertThat(event.ingestionRunId()).isEqualTo(RUN_ID);
            assertThat(event.articleId()).isEqualTo(ARTICLE_ID);
        });
        assertThat(ingestedCount).hasValue(1);
    }

    @Test
    void doesNotAppendAnotherEventForADuplicateDelivery() {
        var events = new ArrayList<NewsReceived>();
        var ingestedCount = new AtomicInteger();
        var ingestArticle = useCase(ArticleSaveOutcome.DUPLICATE, events, ingestedCount);

        var outcome =
                ingestArticle.execute(SOURCE_ID, RUN_ID, CORRELATION_ID, FetchedArticle.withoutPayload(article()));

        assertThat(outcome).isEqualTo(ArticleSaveOutcome.DUPLICATE);
        assertThat(events).isEmpty();
        assertThat(ingestedCount).hasValue(0);
    }

    private IngestArticle useCase(ArticleSaveOutcome outcome, List<NewsReceived> events, AtomicInteger ingestedCount) {
        ArticleStore store = (sourceId, runId, article) -> new ArticleSaveResult(ARTICLE_ID, outcome);
        return new IngestArticle(store, events::add, ingestedCount::incrementAndGet, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private NewsArticle article() {
        return new NewsArticle(
                "provider-id",
                URI.create("https://aggregator.test/articles/provider-id"),
                URI.create("https://publisher.test/articles/story"),
                "Energy market update",
                "Reuters",
                Instant.parse("2026-10-02T12:00:00Z"),
                "A sufficiently useful article body.",
                "en");
    }
}
