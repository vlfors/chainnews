package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkScriptedReportTest {

    @Test
    void reportsPersistedDiscoveryReasonWhenNoCandidateWasCreated() {
        var selection = Map.<String, Object>of(
                "status", "NOT_SELECTED",
                "reasonCodes", "[\"TIME_UNKNOWN\"]");

        assertThat(CausalBenchmarkScriptedReport.terminalReason(
                        "NO_CANDIDATE", selection, null, null, List.of(), List.of(), List.of()))
                .isEqualTo("DISCOVERY:NOT_SELECTED:[\"TIME_UNKNOWN\"]");
    }

    @Test
    void reportsLastReviewWithItsDecisionAndHardBlockReasons() {
        var reviews = List.of(
                "TERRA:LLM_UNRESOLVED:decision=[\"INSUFFICIENT_EVIDENCE\"]:blocks=[]",
                "SOL:TECHNICAL_BLOCKED:decision=[]:blocks=[\"SCHEMA_REPAIR_EXHAUSTED\"]");

        assertThat(CausalBenchmarkScriptedReport.terminalReason(
                        "REVIEWED", null, "ACTIVE", "SUPPORTED:[]", List.of(), reviews, List.of()))
                .isEqualTo("REVIEW:" + reviews.getLast());
    }

    @Test
    void reportsCausalityFailureAfterCandidateCreation() {
        var groups = List.of("1:FAILED:pair=FAILED:pairError=RESPONSE_DECODE");

        assertThat(CausalBenchmarkScriptedReport.terminalReason(
                        "CANDIDATE", null, "ACTIVE", null, List.of(), List.of(), groups))
                .isEqualTo("CAUSALITY:" + groups.getLast());
    }
}
