package dev.vlfors.chainnews.validation.internal.adapter.web;

import dev.vlfors.chainnews.validation.internal.application.decision.PublishShadowCausalDecisions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = ShadowCausalDecisionAdminController.class,
        properties = "chainnews.validation.shadow-promotion-admin.enabled=true")
@Import(ShadowCausalDecisionAdminSecurityConfiguration.class)
class ShadowCausalDecisionAdminControllerTest {
    private static final String PATH = "/api/v1/admin/relations/shadow-promotions";

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    PublishShadowCausalDecisions publish;

    @Test
    void promotionRequiresRelationOperatorAndReturnsCounts() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(PATH).with(user("budget").roles("BUDGET_OPERATOR")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(publish);

        when(publish.publish(ArgumentMatchers.eq(50), any(UUID.class)))
                .thenReturn(new PublishShadowCausalDecisions.Result(4, 4, 0, 0, false));
        mockMvc.perform(post(PATH).param("limit", "50").with(user("operator").roles("RELATION_OPERATOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(4))
                .andExpect(jsonPath("$.published").value(4))
                .andExpect(jsonPath("$.remaining").value(false));
        verify(publish).publish(ArgumentMatchers.eq(50), any(UUID.class));
    }
}
