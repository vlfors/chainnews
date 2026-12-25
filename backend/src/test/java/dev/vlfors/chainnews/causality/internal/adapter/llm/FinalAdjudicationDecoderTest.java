package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.application.analysis.LunaDossier;
import dev.vlfors.chainnews.causality.internal.application.analysis.ReviewSchemaException;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FinalAdjudicationDecoderTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void finalPromptMakesTheFieldRulesExplicitInEnglish() {
        var resources = CausalModelReviewResources.loadFinal();

        assertThat(resources.system())
                .contains("Mandatory field consistency rules")
                .contains("For `LLM_ACCEPT`, `relationType` must be exactly `CAUSES` or `CONTRIBUTES_TO`")
                .contains("must always be JSON arrays, never null")
                .contains("`confidence` must be a JSON number from 0 through 1");
        assertThat(resources.schema())
                .contains("\"const\": \"LLM_ACCEPT\"")
                .contains("\"relationType\": {\"type\": \"null\"}");
    }

    @Test
    void aFinalVerdictKeepsReportedWithoutReconstructingLuna() {
        var raw = """
                {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","evidenceLevel":"REPORTED",
                "direction":"FORWARD","directionEvidenceIds":["e1"],"caseEvidenceIds":["e1"],
                "counterEvidenceIds":[],"mechanismSteps":[{"description":"presented link","supportBasis":"CASE_EVIDENCE","evidenceIds":["e1"]}],
                "alternatives":[],"temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                "confidence":0.6,"reasonCodes":["REPORTED"],"rationale":"The catalog presents the explanation."}
                """;

        var verdict = new FinalAdjudicationDecoder(mapper).decode(raw);

        assertThat(verdict.finalAdjudication().evidenceLevel()).isEqualTo(FinalAdjudication.EvidenceLevel.REPORTED);
        assertThat(verdict.finalAdjudication().canonical()).contains("final-adjudication-v2");
    }

    @Test
    void anUnknownFieldIsATechnicalFailure() {
        var raw = """
                {"outcome":"LLM_REJECT","relationType":null,"evidenceLevel":"HYPOTHESIZED",
                "direction":"UNRESOLVED","directionEvidenceIds":["e1"],"caseEvidenceIds":[],
                "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
                "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                "confidence":0.2,"reasonCodes":["NO"],"rationale":"No.","extra":true}
                """;

        assertThatThrownBy(() -> new FinalAdjudicationDecoder(mapper).decode(raw))
                .isInstanceOf(CausalityContractException.class);
    }

    @Test
    void anAcceptedVerdictCannotHaveANullRelationType() {
        var raw = """
                {"outcome":"LLM_ACCEPT","relationType":null,"evidenceLevel":"SUPPORTED",
                "direction":"FORWARD","directionEvidenceIds":["e1"],"caseEvidenceIds":["e1"],
                "counterEvidenceIds":[],"mechanismSteps":[{"description":"supported step","supportBasis":"CASE_EVIDENCE","evidenceIds":["e1"]}],
                "alternatives":[],"temporalAssessment":"COMPATIBLE","temporalEvidenceIds":["e1"],
                "confidence":0.8,"reasonCodes":["SUPPORTED"],"rationale":"The case evidence supports the direction."}
                """;

        assertThatThrownBy(() -> new FinalAdjudicationDecoder(mapper).decode(raw))
                .isInstanceOf(ReviewSchemaException.class)
                .hasMessageContaining("only an accepted review has a relation type");
    }

    @Test
    void emptyEvidenceStaysASchemaViolation() {
        var raw = """
                {"outcome":"LLM_UNRESOLVED","relationType":null,"evidenceLevel":"HYPOTHESIZED",
                "direction":"UNRESOLVED","directionEvidenceIds":[],"caseEvidenceIds":[],
                "counterEvidenceIds":[],"mechanismSteps":[],"alternatives":[],
                "temporalAssessment":"UNRESOLVED","temporalEvidenceIds":[],
                "confidence":0.2,"reasonCodes":["INSUFFICIENT_EVIDENCE"],"rationale":"Empty evidence."}
                """;

        assertThatThrownBy(() -> new FinalAdjudicationDecoder(mapper).decode(raw))
                .isInstanceOf(ReviewSchemaException.class)
                .satisfies(failure -> assertThat(((ReviewSchemaException) failure).violations())
                        .contains("evidence is empty"));
    }

    @Test
    void aDossierSeparatesCaseEvidenceFromBackgroundAndDoesNotAccept() {
        var raw = """
                {"direction":"FORWARD","caseEvidenceIds":["case"],"backgroundEvidenceIds":["background"],
                "rationale":"The catalog separates the two."}
                """;

        var dossier = new LunaDossierDecoder(mapper).decode(raw);

        assertThat(dossier.direction()).isEqualTo(FinalAdjudication.Direction.FORWARD);
        assertThat(dossier.caseEvidenceIds()).containsExactly("case");
        assertThat(dossier.backgroundEvidenceIds()).containsExactly("background");
        assertThat(LunaDossier.PROMPT_VERSION).isEqualTo("causal-prompt-v4");
    }
}
