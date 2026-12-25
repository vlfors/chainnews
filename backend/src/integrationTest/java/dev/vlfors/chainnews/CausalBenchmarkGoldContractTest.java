package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkGoldContractTest {
    @Test
    void freezesTheV6DenominatorsThresholdsAndScriptedEvidenceLabel() {
        var contract = CausalBenchmarkGoldContract.freeze(ScriptedBenchmarkChat.readSet());

        assertThat(contract)
                .containsEntry("version", "implicit-causality-gold-v3")
                .containsEntry("corpusVersion", "causal-benchmark-v6")
                .containsEntry("goldArticles", 19)
                .containsEntry("goldMentions", 25)
                .containsEntry("goldPairs", 10)
                .containsEntry("allowedIncidentalRelations", 0)
                .containsEntry("scriptedEvidenceLabel", "PIPELINE_CONTRACT_ONLY");
        assertThat(contract.get("endpointEquivalence").toString()).contains("matched mention", "canonical Event");
        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Map<String, Object>>) contract.get("metrics");
        assertThat(metrics.get("goldSourceClaimExtractionRecall"))
                .containsEntry("denominator", 2)
                .containsEntry("threshold", 0.80);
        assertThat(metrics.get("discoveryRecallAfterChannelUnion"))
                .containsEntry("denominator", 8)
                .containsEntry("threshold", 0.80);
        assertThat(metrics.get("strictEndToEndAccuracy"))
                .containsEntry("denominator", 10)
                .containsEntry("threshold", 0.80);
        assertThat(metrics.get("expectedAcceptRecall"))
                .containsEntry("denominator", 6)
                .containsEntry("threshold", 0.80);
        assertThat(metrics.get("bindingPrecision"))
                .containsEntry("denominator", 20)
                .containsEntry("threshold", 0.95);
        assertThat(metrics.get("publicationSafety"))
                .containsEntry("denominator", 4)
                .containsEntry("threshold", 1.0);
        assertThat(metrics.get("positivePublicationControl"))
                .containsEntry("denominator", 1)
                .containsEntry("threshold", 1.0);
    }

    @Test
    void separatesV6ImplicitExplicitUncertainAndNegativeDenominators() {
        var contract = CausalBenchmarkGoldContract.freeze(ScriptedBenchmarkChat.readSet());

        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Map<String, Object>>) contract.get("metrics");
        assertThat(metrics.get("implicitDiscoveryRecall"))
                .containsEntry("denominator", 4)
                .containsEntry("threshold", 1.0);
        assertThat(metrics.get("implicitMechanismAssemblyRecall"))
                .containsEntry("denominator", 4)
                .containsEntry("threshold", 1.0);
        assertThat(metrics.get("implicitFinalDecisionRecall"))
                .containsEntry("denominator", 4)
                .containsEntry("threshold", 1.0);
        assertThat(metrics.get("explicitControlFinalAccuracy")).containsEntry("denominator", 2);
        assertThat(metrics.get("uncertainFinalAccuracy")).containsEntry("denominator", 2);
        assertThat(metrics.get("hardNegativeFinalAccuracy"))
                .containsEntry("denominator", 2)
                .containsEntry("threshold", 1.0);
    }
}
