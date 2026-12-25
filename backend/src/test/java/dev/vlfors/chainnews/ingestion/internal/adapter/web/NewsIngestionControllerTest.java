package dev.vlfors.chainnews.ingestion.internal.adapter.web;

import dev.vlfors.chainnews.ingestion.internal.application.FetchNews;
import dev.vlfors.chainnews.ingestion.internal.application.FetchNewsResult;
import dev.vlfors.chainnews.ingestion.internal.application.IngestionAlreadyRunningException;
import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceDisabledException;
import dev.vlfors.chainnews.ingestion.internal.application.NewsSourceUnavailableException;
import dev.vlfors.chainnews.ingestion.internal.application.UnknownNewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NewsIngestionControllerTest {

    private FetchNews fetchNews;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        fetchNews = mock(FetchNews.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new NewsIngestionController(fetchNews))
                .setControllerAdvice(new NewsIngestionExceptionHandler())
                .build();
    }

    @Test
    void returnsSuccessfulIngestionResult() throws Exception {
        when(fetchNews.execute(eq("google-news"), any(NewsQuery.class))).thenReturn(new FetchNewsResult(2, 1, 1, 0));

        mockMvc.perform(post("/api/v1/ingestion/google-news")
                        .queryParam("query", "energy markets")
                        .queryParam("language", "en")
                        .queryParam("country", "US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.discovered").value(2))
                .andExpect(jsonPath("$.stored").value(1))
                .andExpect(jsonPath("$.duplicates").value(1))
                .andExpect(jsonPath("$.failed").value(0));
    }

    @ParameterizedTest
    @MethodSource("errorMappings")
    void mapsApplicationErrorsToStableHttpContract(RuntimeException exception, int expectedStatus, String expectedTitle)
            throws Exception {
        when(fetchNews.execute(eq("test-source"), any(NewsQuery.class))).thenThrow(exception);

        mockMvc.perform(post("/api/v1/ingestion/test-source").queryParam("query", "energy markets"))
                .andExpect(status().is(expectedStatus))
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.status").value(expectedStatus))
                .andExpect(jsonPath("$.title").value(expectedTitle))
                .andExpect(jsonPath("$.detail").value(exception.getMessage()));
    }

    private static Stream<Arguments> errorMappings() {
        return Stream.of(
                Arguments.of(new UnknownNewsSourceException("test-source"), 404, "Unknown news source"),
                Arguments.of(new NewsSourceDisabledException("test-source"), 409, "News source disabled"),
                Arguments.of(new NewsSourceUnavailableException("test-source"), 409, "News source unavailable"),
                Arguments.of(new IngestionAlreadyRunningException("test-source"), 409, "Ingestion already running"),
                Arguments.of(new IllegalArgumentException("query must not be blank"), 400, "Invalid ingestion request"),
                Arguments.of(new NewsSourceException("Provider is unavailable"), 502, "News provider error"));
    }
}
