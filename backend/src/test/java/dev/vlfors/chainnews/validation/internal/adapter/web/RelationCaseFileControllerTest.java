package dev.vlfors.chainnews.validation.internal.adapter.web;

import dev.vlfors.chainnews.validation.acceptedrelations.EventRelationView;
import dev.vlfors.chainnews.validation.acceptedrelations.RelationCaseFile;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RelationCaseFileControllerTest {
    private final UUID relationId = UUID.randomUUID();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new RelationCaseFileController(
                    id -> id.equals(relationId) ? Optional.of(caseFile()) : Optional.empty()))
            .build();

    @Test
    void servesTheReadOnlyCaseFileOrNotFound() throws Exception {
        mvc.perform(get("/api/v1/relations/{id}", relationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.relation.scoreKind").value("POLICY_SUPPORT_SCORE"))
                .andExpect(jsonPath("$.relation.confidence").doesNotExist())
                .andExpect(jsonPath("$.decision.outcome").value("ACCEPT"));
        mvc.perform(get("/api/v1/relations/{id}", UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/relations/{id}", relationId)).andExpect(status().isMethodNotAllowed());
    }

    private RelationCaseFile caseFile() {
        var now = Instant.parse("2026-11-03T10:00:00Z");
        var view = new EventRelationView(
                relationId,
                1,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "CONTRIBUTES_TO",
                "ACTIVE",
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                0.87,
                "POLICY_SUPPORT_SCORE",
                "causal-support-score-v1",
                "causal-decision-v1",
                now,
                null,
                null);
        return new RelationCaseFile(
                view,
                null,
                null,
                null,
                "CONTRIBUTES_TO",
                "SUPPORTED",
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new RelationCaseFile.Decision(
                        view.decisionId(),
                        1,
                        "ACCEPT",
                        "POLICY",
                        List.of("ACCEPTED_CONTRIBUTION_SUPPORTED"),
                        0.87,
                        "POLICY_SUPPORT_SCORE",
                        "causal-verification-v1",
                        "causal-support-score-v1",
                        "causal-decision-v1",
                        now));
    }
}
