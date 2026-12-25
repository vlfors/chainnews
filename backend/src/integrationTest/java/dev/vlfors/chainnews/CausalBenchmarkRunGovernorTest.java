package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkRunGovernorTest {
    @Test
    void localStageLimitIsReportedWithoutStoppingTheRun() {
        var decision = CausalBenchmarkRunGovernor.decide("FINAL_PATH_PROVIDER_TIMEOUT", null, 0.21, 3.00);

        assertThat(decision.stopRun()).isFalse();
        assertThat(decision.terminalReason()).isNull();
        assertThat(decision.localReason()).isEqualTo("FINAL_PATH_PROVIDER_TIMEOUT");
    }

    @Test
    void onlyTheCentralGovernorPromotesGlobalResourceStops() {
        assertThat(CausalBenchmarkRunGovernor.decide(null, "CALL_LIMIT", 0.21, 3.00))
                .extracting(
                        CausalBenchmarkRunGovernor.Decision::stopRun,
                        CausalBenchmarkRunGovernor.Decision::terminalReason)
                .containsExactly(true, "CALL_LIMIT");
        assertThat(CausalBenchmarkRunGovernor.decide(null, null, 3.00, 3.00))
                .extracting(
                        CausalBenchmarkRunGovernor.Decision::stopRun,
                        CausalBenchmarkRunGovernor.Decision::terminalReason)
                .containsExactly(true, "USD_LIMIT");
    }

    @Test
    void unavailableBudgetAccountingRemainsAGlobalSafetyDecision() {
        var decision = CausalBenchmarkRunGovernor.decide("FINAL_PATH_PROVIDER_USAGE_UNAVAILABLE", null, 0.21, 3.00);

        assertThat(decision.stopRun()).isTrue();
        assertThat(decision.terminalReason()).isEqualTo("FINAL_PATH_PROVIDER_USAGE_UNAVAILABLE");
    }
}
