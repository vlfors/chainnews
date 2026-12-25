package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewAdmissionPolicyTest {
    private final ReviewAdmissionPolicy policy = new ReviewAdmissionPolicy("admission-test-v1", 10);

    @Test
    void supportedEvidenceIsPrimaryButSearchOnlyUncertaintyIsNeverPrimary() {
        var id = UUID.randomUUID();
        assertThat(policy.decide(new ReviewAdmissionPolicy.Input(id, "SUPPORTED", true, false, true))
                        .outcome())
                .isEqualTo(ReviewAdmissionDecision.Outcome.PRIMARY);
        assertThat(new ReviewAdmissionPolicy(0)
                        .decide(new ReviewAdmissionPolicy.Input(
                                id,
                                "a".repeat(64),
                                "UNDETERMINED",
                                true,
                                false,
                                ReviewAdmissionPolicy.EvidenceClass.SEARCH_HYPOTHESIS))
                        .outcome())
                .isEqualTo(ReviewAdmissionDecision.Outcome.DEFER);
        assertThat(policy.decide(new ReviewAdmissionPolicy.Input(id, "NOT_SUPPORTED", true, false, true))
                        .outcome())
                .isIn(ReviewAdmissionDecision.Outcome.DEFER, ReviewAdmissionDecision.Outcome.RECALL_AUDIT);
    }

    @Test
    void retrievedIntermediateContextStartsMechanismDiscoveryWithoutPrejudgingTheVerdict() {
        var decision = policy.decide(
                new ReviewAdmissionPolicy.Input(UUID.randomUUID(), "a".repeat(64), "UNDETERMINED", true, false, true));

        assertThat(decision.outcome()).isEqualTo(ReviewAdmissionDecision.Outcome.MECHANISM_DISCOVERY);
        assertThat(decision.reasonCodes()).containsExactly("MECHANISM_DISCOVERY_REQUIRED", "PARTIAL_GROUNDED_PATH");
        assertThat(decision.admitted()).isTrue();
    }

    @Test
    void evidenceClassesSetStrictPriorityWithoutDroppingSearchHypotheses() {
        var id = UUID.randomUUID();
        var exact = policy.decide(new ReviewAdmissionPolicy.Input(
                id,
                "a".repeat(64),
                "UNDETERMINED",
                true,
                false,
                ReviewAdmissionPolicy.EvidenceClass.EXACT_RELATION_CLAIM));
        var full = policy.decide(new ReviewAdmissionPolicy.Input(
                id,
                "a".repeat(64),
                "UNDETERMINED",
                true,
                false,
                ReviewAdmissionPolicy.EvidenceClass.FULL_GROUNDED_PATH));
        var partial = policy.decide(new ReviewAdmissionPolicy.Input(
                id, "a".repeat(64), "UNDETERMINED", true, false, ReviewAdmissionPolicy.EvidenceClass.PARTIAL_PATH));
        var inferred = policy.decide(new ReviewAdmissionPolicy.Input(
                id,
                "a".repeat(64),
                "UNDETERMINED",
                true,
                false,
                ReviewAdmissionPolicy.EvidenceClass.FACT_INFERENCE_PATH));
        var search = new ReviewAdmissionPolicy(0)
                .decide(new ReviewAdmissionPolicy.Input(
                        id,
                        "a".repeat(64),
                        "UNDETERMINED",
                        true,
                        false,
                        ReviewAdmissionPolicy.EvidenceClass.SEARCH_HYPOTHESIS));

        assertThat(exact.priority()).isGreaterThan(full.priority());
        assertThat(full.priority()).isGreaterThan(partial.priority());
        assertThat(partial.priority()).isGreaterThan(inferred.priority());
        assertThat(inferred.priority()).isGreaterThan(search.priority());
        assertThat(inferred.outcome()).isEqualTo(ReviewAdmissionDecision.Outcome.MECHANISM_DISCOVERY);
        assertThat(inferred.reasonCodes()).contains("FACT_INFERENCE_PATH");
        assertThat(search.outcome()).isEqualTo(ReviewAdmissionDecision.Outcome.DEFER);
        assertThat(search.reasonCodes()).containsExactly("SEARCH_HYPOTHESIS_WITHOUT_CAUSAL_EVIDENCE");
    }

    @Test
    void staleOrNegativeAssessmentCannotEnterMechanismDiscovery() {
        var id = UUID.randomUUID();
        assertThat(policy.decide(new ReviewAdmissionPolicy.Input(id, "a".repeat(64), "UNDETERMINED", true, true, true))
                        .outcome())
                .isEqualTo(ReviewAdmissionDecision.Outcome.DEFER);
        assertThat(policy.decide(
                                new ReviewAdmissionPolicy.Input(id, "a".repeat(64), "NOT_SUPPORTED", true, false, true))
                        .outcome())
                .isIn(ReviewAdmissionDecision.Outcome.DEFER, ReviewAdmissionDecision.Outcome.RECALL_AUDIT);
    }

    @Test
    void auditMembershipIsStableForTheSamePolicyVersion() {
        var id = UUID.randomUUID();
        assertThat(policy.auditMember(id)).isEqualTo(policy.auditMember(id));
        assertThat(policy.auditMember(id, "a".repeat(64))).isEqualTo(policy.auditMember(id, "a".repeat(64)));
    }

    @Test
    void budgetAvailabilityDoesNotChangeSemanticAdmission() {
        var id = UUID.randomUUID();
        var available = policy.decide(new ReviewAdmissionPolicy.Input(id, "SUPPORTED", true, false, true));
        var exhausted = policy.decide(new ReviewAdmissionPolicy.Input(id, "SUPPORTED", true, false, false));

        assertThat(exhausted).isEqualTo(available);
    }
}
