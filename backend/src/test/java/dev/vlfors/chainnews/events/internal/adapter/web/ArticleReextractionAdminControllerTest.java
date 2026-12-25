package dev.vlfors.chainnews.events.internal.adapter.web;

import dev.vlfors.chainnews.events.internal.adapter.messaging.ArticleReextractionRequests;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = ArticleReextractionAdminController.class,
        properties = {
            "chainnews.events.extraction.enabled=true",
            "chainnews.events.extraction.reextraction-admin.enabled=true"
        })
@Import(ArticleReextractionAdminSecurityConfiguration.class)
class ArticleReextractionAdminControllerTest {
    private static final String PATH = "/api/v1/admin/events/reextraction";

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    ArticleReextractionRequests requests;

    @MockitoBean
    MeterRegistry meterRegistry;

    @ParameterizedTest
    @ValueSource(strings = {"", "/propositions"})
    void spendingRequiresAnAuthenticatedExtractionOperator(String suffix) throws Exception {
        mockMvc.perform(post(PATH + suffix).param("maxArticles", "10").param("budgetUsd", "1"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(PATH + suffix)
                        .param("maxArticles", "10")
                        .param("budgetUsd", "1")
                        .with(csrf())
                        .with(user("viewer").roles("VIEWER")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(requests);
    }

    @Test
    void reportsWhatWasQueuedAndWhyItStopped() throws Exception {
        when(requests.request(eq(300), any()))
                .thenReturn(new ArticleReextractionRequests.Result(
                        UUID.randomUUID(), 200, 90, new BigDecimal("1.000"), new BigDecimal("0.005"), "BUDGET"));

        mockMvc.perform(post(PATH)
                        .param("maxArticles", "300")
                        .param("budgetUsd", "1")
                        .with(user("operator").roles("EXTRACTION_OPERATOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queued").value(200))
                .andExpect(jsonPath("$.remaining").value(90))
                .andExpect(jsonPath("$.stoppedBy").value("BUDGET"));
    }

    @Test
    void rejectsInvalidLimitsAsBadRequest() throws Exception {
        when(requests.request(anyInt(), any())).thenThrow(new IllegalArgumentException("budgetUsd must be positive"));

        mockMvc.perform(post(PATH)
                        .param("maxArticles", "1")
                        .param("budgetUsd", "0")
                        .with(user("operator").roles("EXTRACTION_OPERATOR")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("budgetUsd must be positive"));
    }
}
