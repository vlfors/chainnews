package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.domain.CausalModelRelationType;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelReviewOutcome;
import dev.vlfors.chainnews.causality.internal.domain.CausalModelTier;
import dev.vlfors.chainnews.causality.internal.domain.FinalAdjudication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FinalAdjudicationContractTest {
    private final UUID source = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @Test
    void reportedAcceptanceDoesNotRequireAnExplicitCue() {
        var verdict = accept(List.of("mention-1"), FinalAdjudication.TemporalAssessment.IMPOSSIBLE);
        var catalog = List.of(new FinalAdjudicationContract.CitedEvidence("mention-1", null, null));

        FinalAdjudicationContract.check(verdict, source, target, catalog);

        assertThat(verdict.evidenceLevel()).isEqualTo(FinalAdjudication.EvidenceLevel.REPORTED);
        assertThat(verdict.temporalAssessment()).isEqualTo(FinalAdjudication.TemporalAssessment.IMPOSSIBLE);
    }

    @Test
    void backgroundKnowledgeWithoutCaseEvidenceIsHypothesized() {
        var verdict = new FinalAdjudication(
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                null,
                FinalAdjudication.EvidenceLevel.HYPOTHESIZED,
                FinalAdjudication.Direction.UNRESOLVED,
                List.of(),
                List.of(),
                List.of(),
                List.of(new FinalAdjudication.MechanismStep(
                        "general channel", FinalAdjudication.SupportBasis.BACKGROUND_KNOWLEDGE, List.of("mention-1"))),
                List.of(),
                FinalAdjudication.TemporalAssessment.UNRESOLVED,
                List.of(),
                "Background only.");

        assertThat(verdict.levelSupportedByCaseEvidence()).isEqualTo(FinalAdjudication.EvidenceLevel.HYPOTHESIZED);
        FinalAdjudicationContract.check(
                verdict, source, target, List.of(new FinalAdjudicationContract.CitedEvidence("mention-1", null, null)));
    }

    @Test
    void supportedWithoutCaseEvidenceIsATechnicalFailure() {
        var verdict = new FinalAdjudication(
                CausalModelReviewOutcome.LLM_UNRESOLVED,
                null,
                FinalAdjudication.EvidenceLevel.SUPPORTED,
                FinalAdjudication.Direction.FORWARD,
                List.of(),
                List.of(),
                List.of(),
                List.of(new FinalAdjudication.MechanismStep(
                        "general channel", FinalAdjudication.SupportBasis.BACKGROUND_KNOWLEDGE, List.of("mention-1"))),
                List.of(),
                FinalAdjudication.TemporalAssessment.COMPATIBLE,
                List.of(),
                "No case evidence.");

        assertThatThrownBy(() -> FinalAdjudicationContract.check(
                        verdict,
                        source,
                        target,
                        List.of(new FinalAdjudicationContract.CitedEvidence("mention-1", null, null))))
                .isInstanceOf(CausalityContractException.class)
                .isNotInstanceOf(ReviewSchemaException.class)
                .hasMessage("background knowledge without case evidence is HYPOTHESIZED");
    }

    @Test
    void anUnknownEvidenceIdIsATechnicalFailure() {
        var verdict = accept(List.of("missing"), FinalAdjudication.TemporalAssessment.COMPATIBLE);

        assertThatThrownBy(() -> FinalAdjudicationContract.check(verdict, source, target, List.of()))
                .isInstanceOf(CausalityContractException.class);
    }

    @Test
    void aReversedClaimCannotSupportForward() {
        var verdict = accept(List.of("claim-1"), FinalAdjudication.TemporalAssessment.COMPATIBLE);

        assertThatThrownBy(() -> FinalAdjudicationContract.check(
                        verdict,
                        source,
                        target,
                        List.of(new FinalAdjudicationContract.CitedEvidence("claim-1", target, source))))
                .isInstanceOf(CausalityContractException.class);
    }

    @Test
    void solIsFinalOnlyWhenAnEscalationExistsAndLunaIsNeverFinal() {
        FinalReviewAuthority.requireFinal(CausalModelTier.TERRA, false);
        FinalReviewAuthority.requireFinal(CausalModelTier.SOL, true);
        assertThatThrownBy(() -> FinalReviewAuthority.requireFinal(CausalModelTier.SOL, false))
                .isInstanceOf(CausalityContractException.class);
        assertThatThrownBy(() -> FinalReviewAuthority.requireFinal(CausalModelTier.LUNA, true))
                .isInstanceOf(CausalityContractException.class);
    }

    private FinalAdjudication accept(List<String> caseIds, FinalAdjudication.TemporalAssessment temporal) {
        return new FinalAdjudication(
                CausalModelReviewOutcome.LLM_ACCEPT,
                CausalModelRelationType.CONTRIBUTES_TO,
                FinalAdjudication.EvidenceLevel.REPORTED,
                FinalAdjudication.Direction.FORWARD,
                caseIds,
                caseIds,
                List.of(),
                List.of(new FinalAdjudication.MechanismStep(
                        "the article presents the link", FinalAdjudication.SupportBasis.CASE_EVIDENCE, caseIds)),
                List.of(),
                temporal,
                List.of(),
                "Reported explanation.");
    }
}
