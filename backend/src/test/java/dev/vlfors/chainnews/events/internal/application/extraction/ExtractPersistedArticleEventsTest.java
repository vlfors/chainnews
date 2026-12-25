package dev.vlfors.chainnews.events.internal.application.extraction;

import dev.vlfors.chainnews.events.internal.application.port.ArticleProcessingStateStore;
import dev.vlfors.chainnews.events.internal.application.port.ExtractionResultStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExtractPersistedArticleEventsTest {

    @Test
    void readsExtractsStoresAndCompletesArticle() {
        var articleId = UUID.randomUUID();
        var requestedRunId = UUID.randomUUID();
        var storedRunId = UUID.randomUUID();
        var article = new ArticleForExtraction(
                articleId,
                "Central bank changes interest rate",
                Instant.parse("2026-10-26T10:00:00Z"),
                "en",
                "The central bank changed its interest rate today.");
        var result = mock(ExtractionResult.class);
        var extraction = mock(ExtractArticleEvents.class);
        var states = mock(ArticleProcessingStateStore.class);
        var results = mock(ExtractionResultStore.class);
        when(extraction.execute(article.forPaidWork(requestedRunId))).thenReturn(result);
        when(results.save(requestedRunId, result)).thenReturn(storedRunId);
        var useCase = new ExtractPersistedArticleEvents(id -> Optional.of(article), states, extraction, results);

        assertThat(useCase.execute(articleId, requestedRunId)).isEqualTo(storedRunId);

        var order = inOrder(states, extraction, results);
        order.verify(states).markProcessing(articleId);
        order.verify(extraction).execute(article.forPaidWork(requestedRunId));
        order.verify(results).save(requestedRunId, result);
        order.verify(states).markCompleted(articleId);
    }

    @Test
    void reextractsWithoutTouchingArticleStateAndLinksSupersededRun() {
        var article = article();
        var requestedRunId = UUID.randomUUID();
        var supersededRunId = UUID.randomUUID();
        var result = mock(ExtractionResult.class);
        var extraction = mock(ExtractArticleEvents.class);
        var states = mock(ArticleProcessingStateStore.class);
        var results = mock(ExtractionResultStore.class);
        when(extraction.execute(article.forPaidWork(requestedRunId))).thenReturn(result);
        when(results.save(requestedRunId, result)).thenReturn(requestedRunId);
        var useCase = new ExtractPersistedArticleEvents(id -> Optional.of(article), states, extraction, results);

        assertThat(useCase.reextract(article.articleId(), requestedRunId, supersededRunId))
                .isEqualTo(requestedRunId);

        verifyNoInteractions(states);
        var order = inOrder(extraction, results);
        order.verify(extraction).execute(article.forPaidWork(requestedRunId));
        order.verify(results).save(requestedRunId, result);
        order.verify(results).recordSupersession(supersededRunId, requestedRunId, requestedRunId);
    }

    @Test
    void doesNotLinkARunToItselfWhenTheFingerprintIsUnchanged() {
        var article = article();
        var existingRunId = UUID.randomUUID();
        var requestedRunId = UUID.randomUUID();
        var result = mock(ExtractionResult.class);
        var extraction = mock(ExtractArticleEvents.class);
        var results = mock(ExtractionResultStore.class);
        when(extraction.execute(article.forPaidWork(requestedRunId))).thenReturn(result);
        when(results.save(ArgumentMatchers.any(), ArgumentMatchers.eq(result))).thenReturn(existingRunId);
        var useCase = new ExtractPersistedArticleEvents(
                id -> Optional.of(article), mock(ArticleProcessingStateStore.class), extraction, results);

        useCase.reextract(article.articleId(), requestedRunId, existingRunId);

        verify(results, never())
                .recordSupersession(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    private static ArticleForExtraction article() {
        return new ArticleForExtraction(
                UUID.randomUUID(),
                "Central bank changes interest rate",
                Instant.parse("2026-10-26T10:00:00Z"),
                "en",
                "The central bank changed its interest rate today.");
    }

    @Test
    void marksDeadLetteredArticleFailed() {
        var articleId = UUID.randomUUID();
        var states = mock(ArticleProcessingStateStore.class);
        var useCase = new ExtractPersistedArticleEvents(
                id -> Optional.empty(), states, mock(ExtractArticleEvents.class), mock(ExtractionResultStore.class));

        useCase.markFailed(articleId, "PROVIDER_FAILED", 1);

        verify(states).markFailed(articleId, "PROVIDER_FAILED", 1);
    }

    @Test
    void rejectsAnEventForAnUnknownArticleBeforeSideEffects() {
        var states = mock(ArticleProcessingStateStore.class);
        var extraction = mock(ExtractArticleEvents.class);
        var results = mock(ExtractionResultStore.class);
        var useCase = new ExtractPersistedArticleEvents(id -> Optional.empty(), states, extraction, results);
        var articleId = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.execute(articleId, UUID.randomUUID()))
                .isInstanceOf(ArticleForExtractionNotFoundException.class)
                .hasMessageContaining(articleId.toString());
        verifyNoInteractions(states, extraction, results);
    }
}
