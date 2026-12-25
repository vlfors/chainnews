package dev.vlfors.chainnews.causality.internal.adapter.llm;

import dev.vlfors.chainnews.causality.internal.application.analysis.CausalityContractException;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CausalModelReviewDecoderTest {
    private final CausalModelReviewDecoder decoder =
            new CausalModelReviewDecoder(JsonMapper.builder().build());

    @Test
    void acceptsOnlyTheClosedModelVerdictEnvelope() {
        var result = decoder.decode("""
                {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","confidence":0.91,"reasonCodes":["MECHANISM_GROUNDED"],"evidenceIds":["e1"],"temporalBasis":"COMPATIBLE","mechanismStatus":"FULLY_GROUNDED","alternativeCauseAssessment":"LOWER","rationale":"Evidence supports the directed relation."}
                """);

        assertThat(result.outcome()).isEqualTo(CausalModelReviewOutcome.LLM_ACCEPT);
        assertThat(result.relationType().name()).isEqualTo("CONTRIBUTES_TO");
        assertThat(result.confidence()).isEqualTo(0.91);
    }

    @Test
    void rejectsProseUnknownPropertiesAndTechnicalOutcomes() {
        assertThatThrownBy(() -> decoder.decode("accept")).isInstanceOf(CausalityContractException.class);
        assertThatThrownBy(() -> decoder.decode("""
                {"outcome":"LLM_ACCEPT","relationType":"CONTRIBUTES_TO","confidence":0.7,"reasonCodes":["X"],"evidenceIds":["e1"],"temporalBasis":"COMPATIBLE","mechanismStatus":"FULLY_GROUNDED","alternativeCauseAssessment":"LOWER","rationale":"x","note":"ignore"}
                """)).isInstanceOf(CausalityContractException.class);
        assertThatThrownBy(() -> decoder.decode("""
                {"outcome":"TECHNICAL_BLOCKED","relationType":null,"confidence":0.7,"reasonCodes":["X"],"evidenceIds":["e1"],"temporalBasis":"COMPATIBLE","mechanismStatus":"FULLY_GROUNDED","alternativeCauseAssessment":"LOWER","rationale":"x"}
                """)).isInstanceOf(CausalityContractException.class);
    }
}
