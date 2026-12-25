package dev.vlfors.chainnews.validation.internal.adapter.web;

import dev.vlfors.chainnews.validation.internal.application.decision.RevokeLlmRelations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = LlmRelationRevocationAdminController.class,
        properties = "chainnews.validation.llm-revocation-admin.enabled=true")
@Import(LlmRelationRevocationAdminSecurityConfiguration.class)
class LlmRelationRevocationAdminControllerTest {
    private static final String PATH = "/api/v1/admin/relations/llm-revocations";

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    RevokeLlmRelations revoke;

    @Test
    void revokingRequiresAnAuthenticatedRelationOperator() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(PATH).with(user("viewer").roles("EXTRACTION_OPERATOR")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(revoke);
    }

    @Test
    void passesFiltersAndReportsWhetherMoreRemain() throws Exception {
        var reviewId = UUID.randomUUID();
        var from = Instant.parse("2026-11-01T00:00:00Z");
        var to = Instant.parse("2026-11-09T00:00:00Z");
        when(revoke.revoke(eq(new RevokeLlmRelations.Filter(reviewId, from, to, 50)), any()))
                .thenReturn(new RevokeLlmRelations.Result(50, 48, true));

        mockMvc.perform(post(PATH)
                        .param("limit", "50")
                        .param("reviewId", reviewId.toString())
                        .param("decidedFrom", from.toString())
                        .param("decidedTo", to.toString())
                        .with(user("operator").roles("RELATION_OPERATOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(50))
                .andExpect(jsonPath("$.revoked").value(48))
                .andExpect(jsonPath("$.remaining").value(true));
        verify(revoke).revoke(eq(new RevokeLlmRelations.Filter(reviewId, from, to, 50)), any());
    }

    @Test
    void rejectsInvalidBoundsAsBadRequestWithoutRevokingAnything() throws Exception {
        mockMvc.perform(post(PATH).param("limit", "0").with(user("operator").roles("RELATION_OPERATOR")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("limit must be within 1..1000"));
        mockMvc.perform(post(PATH)
                        .param("decidedFrom", "2026-11-09T00:00:00Z")
                        .param("decidedTo", "2026-11-01T00:00:00Z")
                        .with(user("operator").roles("RELATION_OPERATOR")))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(revoke);
    }
}
