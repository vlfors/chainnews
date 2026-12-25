package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.IngestArticle;
import dev.vlfors.chainnews.ingestion.internal.application.port.ArticleSaveOutcome;
import dev.vlfors.chainnews.ingestion.internal.application.port.FetchedArticle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ArticleIngestionControllerTest {

    private IngestArticle ingestArticle;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ingestArticle = mock(IngestArticle.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ArticleIngestionController(ingestArticle))
                .setControllerAdvice(new NewsIngestionExceptionHandler())
                .build();
    }

    @Test
    void delegatesManualArticleToExistingUseCase() throws Exception {
        var sourceId = UUID.randomUUID();
        var runId = UUID.randomUUID();
        var correlationId = UUID.randomUUID();
        when(ingestArticle.execute(eq(sourceId), eq(runId), eq(correlationId), any(FetchedArticle.class)))
                .thenReturn(ArticleSaveOutcome.STORED);

        mockMvc.perform(post("/api/v1/articles").contentType("application/json").content("""
                                {
                                  "sourceId": "%s",
                                  "ingestionRunId": "%s",
                                  "correlationId": "%s",
                                  "providerExternalId": "manual-42",
                                  "originalUrl": "https://example.com/story?ref=feed",
                                  "canonicalUrl": "https://example.com/story",
                                  "title": "Acme launches a satellite",
                                  "publisher": "Example News",
                                  "publishedAt": "2026-10-29T06:00:00Z",
                                  "content": "Acme launched a satellite today.",
                                  "language": "EN"
                                }
                                """.formatted(
                                sourceId, runId, correlationId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.outcome").value("STORED"))
                .andExpect(jsonPath("$.correlationId").value(correlationId.toString()));

        var article = ArgumentCaptor.forClass(FetchedArticle.class);
        verify(ingestArticle).execute(eq(sourceId), eq(runId), eq(correlationId), article.capture());
        assertThat(article.getValue().article().title()).isEqualTo("Acme launches a satellite");
        assertThat(article.getValue().article().language()).isEqualTo("en");
        assertThat(article.getValue().payloads()).isEmpty();
    }

    @Test
    void reportsDuplicateWithoutCreatingAnotherResource() throws Exception {
        when(ingestArticle.execute(any(), any(), any(), any())).thenReturn(ArticleSaveOutcome.DUPLICATE);

        mockMvc.perform(post("/api/v1/articles").contentType("application/json").content(validRequest()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DUPLICATE"));
    }

    @Test
    void rejectsInvalidArticleBeforeCallingUseCase() throws Exception {
        mockMvc.perform(post("/api/v1/articles")
                        .contentType("application/json")
                        .content(validRequest().replace("https://example.com/story\"", "file:story\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid ingestion request"));
    }

    private static String validRequest() {
        return """
                {
                  "sourceId": "%s",
                  "ingestionRunId": "%s",
                  "correlationId": "%s",
                  "originalUrl": "https://example.com/story",
                  "canonicalUrl": "https://example.com/story",
                  "title": "Title",
                  "publisher": "Publisher",
                  "publishedAt": "2026-10-29T06:00:00Z",
                  "content": "Article content",
                  "language": "en"
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }
}
