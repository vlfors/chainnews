package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SolArbitrationPolicyTest {
    private final SolArbitrationPolicy policy = new SolArbitrationPolicy();

    @Test
    void ordinaryUnresolvedDoesNotSpendSolButMaterialConflictDoes() {
        var ordinary = policy.decide(new SolArbitrationPolicy.Input(
                CausalModelReviewOutcome.LLM_UNRESOLVED, null, "UNDETERMINED", null, false, null, true));
        var conflict = policy.decide(new SolArbitrationPolicy.Input(
                CausalModelReviewOutcome.LLM_REJECT, null, "SUPPORTED", null, false, null, true));

        assertThat(ordinary.outcome()).isEqualTo(SolArbitrationDecision.Outcome.DEFER);
        assertThat(conflict.outcome()).isEqualTo(SolArbitrationDecision.Outcome.ARBITRATE);
    }

    @Test
    void materialEvidenceAndRiskNeverSpendSolWithoutATerraLunaConflict() {
        var risk = new ReviewRiskRequest(UUID.randomUUID(), true, true, false, List.of("HIGH_RISK"), "test-v1");

        var decision = policy.decide(new SolArbitrationPolicy.Input(
                CausalModelReviewOutcome.LLM_ACCEPT,
                CausalModelRelationType.CONTRIBUTES_TO,
                "UNDETERMINED",
                null,
                true,
                risk,
                true));

        assertThat(decision.outcome()).isEqualTo(SolArbitrationDecision.Outcome.DEFER);
        assertThat(decision.reasonCodes()).containsExactly("NO_TERRA_LUNA_CONFLICT");
    }
}
