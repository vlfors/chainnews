package dev.vlfors.chainnews.causality.internal.adapter.persistence;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class JacksonVerificationReportMaterializerTest {
    @Test
    void ignoresRunIdentityButKeepsStructuralVerdicts() {
        var materializer = new JacksonVerificationReportMaterializer(new ObjectMapper());

        assertThat(materializer.material(report("PASS", "analysis-a")))
                .isEqualTo(materializer.material(report("PASS", "analysis-b")))
                .isNotEqualTo(materializer.material(report("FAIL", "analysis-a")));
    }

    private static String report(String temporalVerdict, String analysisId) {
        return """
                {"analysisId":"%s","verificationPolicyVersion":"verification-v1","temporalOutcome":"INDETERMINATE",
                "temporal":{"verdict":"%s","reasonCodes":["LATE"]},"evidence":{"verdict":"PASS","reasonCodes":[]},
                "mechanism":{"verdict":"PASS","reasonCodes":[]},"alternatives":{"verdict":"PASS","reasonCodes":[]},
                "consistency":{"verdict":"PASS","reasonCodes":[]},"evidenceRefs":[],
                "facts":{"contractSupported":true,"identityViolated":false,"assessmentConclusion":"UNDETERMINED",
                "recommendedRelationType":"CONTRIBUTES_TO","upstreamReasonCodes":[],"unknownUpstreamCodes":[],
                "blockingUncertaintyCodes":[],"qualityStatus":"PASSED","steps":[],"alternatives":[],
                "explicitClaimOrder":false}}
                """.formatted(analysisId, temporalVerdict);
    }
}
