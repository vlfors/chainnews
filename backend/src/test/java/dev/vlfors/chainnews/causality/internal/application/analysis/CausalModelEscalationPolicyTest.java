package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CausalModelEscalationPolicyTest {
    private static final Set<String> HARD_BLOCKS = Set.of(
            "IDENTITY_VIOLATION",
            "ANALYSIS_DETAIL_MISMATCH",
            "STALE_ANALYSIS_GENERATION",
            "EVIDENCE_MISSING",
            "EVIDENCE_FINGERPRINT_MISMATCH",
            "EVIDENCE_TARGET_MISMATCH",
            "ASSESSMENT_CONTRACT_UNSUPPORTED",
            "UNKNOWN_UPSTREAM_CODE");
    private final CausalModelEscalationPolicy policy = new CausalModelEscalationPolicy();

    @Test
    void routesSemanticDefersThroughLunaTerraAndSol() {
        assertThat(policy.route(CausalModelTier.LUNA, List.of("TEMPORAL_INDETERMINATE", "CAUSES_REQUIRES_REVIEW")))
                .extracting(
                        CausalModelEscalationPolicy.Routing::nextTier, CausalModelEscalationPolicy.Routing::reasonCodes)
                .containsExactly(CausalModelTier.TERRA, List.of("CAUSES_REQUIRES_REVIEW", "TEMPORAL_INDETERMINATE"));
        assertThat(policy.route(CausalModelTier.TERRA, List.of("BLOCKING_UNCERTAINTY"))
                        .nextTier())
                .isNull();
        assertThat(policy.route(CausalModelTier.TERRA, List.of(CausalModelEscalationPolicy.TERRA_REJECTS_LUNA_SUPPORT))
                        .nextTier())
                .isEqualTo(CausalModelTier.SOL);
        var exhausted = policy.route(CausalModelTier.SOL, List.of("BLOCKING_UNCERTAINTY"));
        assertThat(exhausted.terminalOutcome()).isEqualTo(CausalModelReviewOutcome.LLM_UNRESOLVED);
        assertThat(exhausted.nextTier()).isNull();
    }

    @Test
    void reportsOnlyTerraVerdictsThatContradictLuna() {
        var accept = CausalModelReviewOutcome.LLM_ACCEPT;
        var type = CausalModelRelationType.CONTRIBUTES_TO;

        assertThat(policy.terraConflicts(CausalModelReviewOutcome.LLM_REJECT, null, "SUPPORTED", "CAUSES"))
                .containsExactly(CausalModelEscalationPolicy.TERRA_REJECTS_LUNA_SUPPORT);
        assertThat(policy.terraConflicts(accept, type, "NOT_SUPPORTED", null))
                .containsExactly(CausalModelEscalationPolicy.TERRA_ACCEPTS_LUNA_NOT_SUPPORTED);
        assertThat(policy.terraConflicts(accept, type, "SUPPORTED", "CAUSES"))
                .containsExactly(CausalModelEscalationPolicy.TERRA_RELATION_TYPE_DIFFERS);
        assertThat(policy.terraConflicts(accept, type, "SUPPORTED", "CONTRIBUTES_TO"))
                .isEmpty();
        assertThat(policy.terraConflicts(accept, type, "UNDETERMINED", null)).isEmpty();
        assertThat(policy.terraConflicts(CausalModelReviewOutcome.LLM_REJECT, null, "CONTESTED", null))
                .isEmpty();
        assertThat(policy.terraConflicts(CausalModelReviewOutcome.LLM_UNRESOLVED, null, "SUPPORTED", "CAUSES"))
                .containsExactly(CausalModelEscalationPolicy.TERRA_UNRESOLVED_LUNA_SUPPORT);
        assertThat(policy.terraConflicts(CausalModelReviewOutcome.LLM_UNRESOLVED, null, "UNDETERMINED", null))
                .isEmpty();
    }

    @Test
    void blocksBrokenEvidenceWithoutCallingAnotherModel() {
        var routing = policy.route(CausalModelTier.LUNA, List.of("TEMPORAL_INDETERMINATE", "EVIDENCE_TARGET_MISMATCH"));

        assertThat(routing.terminalOutcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
        assertThat(routing.nextTier()).isNull();
        assertThat(routing.reasonCodes()).containsExactly("EVIDENCE_TARGET_MISMATCH");
    }

    @Test
    void routesEveryNonHardBlockDeferForAdjudication() {
        assertThat(policy.route(CausalModelTier.LUNA, List.of("COUNTER_EVIDENCE_NOT_FOUND")))
                .extracting(
                        CausalModelEscalationPolicy.Routing::terminalOutcome,
                        CausalModelEscalationPolicy.Routing::nextTier,
                        CausalModelEscalationPolicy.Routing::reasonCodes)
                .containsExactly(null, CausalModelTier.TERRA, List.of("COUNTER_EVIDENCE_NOT_FOUND"));
    }

    @Test
    void temporalEvidenceIsVisibleToReviewRatherThanAJavaVeto() {
        var routing =
                policy.route(CausalModelTier.LUNA, List.of("TEMPORAL_INCOMPATIBLE", "TEMPORAL_ASSESSMENT_MISMATCH"));

        assertThat(routing.terminalOutcome()).isNull();
        assertThat(routing.nextTier()).isEqualTo(CausalModelTier.TERRA);
    }

    @ParameterizedTest
    @EnumSource(ReasonCode.class)
    void classifiesEveryValidationReasonWithoutDroppingIt(ReasonCode reason) {
        var routing = policy.route(CausalModelTier.LUNA, List.of(reason.name()));

        if (HARD_BLOCKS.contains(reason.name())) {
            assertThat(routing.terminalOutcome()).isEqualTo(CausalModelReviewOutcome.TECHNICAL_BLOCKED);
            assertThat(routing.nextTier()).isNull();
        } else {
            assertThat(routing.terminalOutcome()).isNull();
            assertThat(routing.nextTier()).isEqualTo(CausalModelTier.TERRA);
        }
        assertThat(routing.reasonCodes()).containsExactly(reason.name());
    }
}
