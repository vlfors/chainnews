package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceLevel;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.ResolutionStatus;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.EvidenceDimensions;
import dev.vlfors.chainnews.validation.internal.domain.RelationEvidenceRef;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** REL-56: what a model accept needs before it becomes an ACCEPT (cases from the CAUS-01 audit). */
class ModelAcceptanceGateTest {
    private static final UUID HYPOTHESIS = UUID.randomUUID();
    private static final UUID ANALYSIS = UUID.randomUUID();
    private static final CheckResult PASS = new CheckResult(CheckResult.Verdict.PASS, List.of());

    @Test
    void plausibleChannelWithoutClaimIsNotEnough() {
        // Samsung pairs: Luna UNDETERMINED, hypothetical step, no relation claim.
        assertThat(ModelAcceptanceGate.grounded(
                        report(facts("UNDETERMINED", VerificationReport.StepSupport.HYPOTHETICAL), List.of(), PASS)))
                .isFalse();
        // Luna SUPPORTED but a step only partially grounded and no claim.
        assertThat(ModelAcceptanceGate.grounded(report(
                        facts("SUPPORTED", VerificationReport.StepSupport.PARTIALLY_SUPPORTED), List.of(), PASS)))
                .isFalse();
    }

    @Test
    void explicitRelationClaimOrFullyGroundedMechanismIsEnough() {
        // DoE loan → Project Elkhorn: explicit unhedged article claim even though Luna stayed UNDETERMINED.
        assertThat(ModelAcceptanceGate.grounded(report(
                        facts("UNDETERMINED", VerificationReport.StepSupport.HYPOTHETICAL),
                        List.of(claim(EvidenceDimensions.AssertionMode.EXPLICIT)),
                        PASS)))
                .isTrue();
        assertThat(ModelAcceptanceGate.grounded(
                        report(facts("SUPPORTED", VerificationReport.StepSupport.SUPPORTED), List.of(), PASS)))
                .isTrue();
    }

    @Test
    void inferredClaimOrFailingMechanismCheckIsNotEnough() {
        assertThat(ModelAcceptanceGate.grounded(report(
                        facts("UNDETERMINED", VerificationReport.StepSupport.HYPOTHETICAL),
                        List.of(claim(EvidenceDimensions.AssertionMode.INFERRED)),
                        PASS)))
                .isFalse();
        assertThat(ModelAcceptanceGate.grounded(report(
                        facts("SUPPORTED", VerificationReport.StepSupport.SUPPORTED),
                        List.of(),
                        new CheckResult(CheckResult.Verdict.FAIL, List.of()))))
                .isFalse();
    }

    @Test
    void evidenceLevelSeparatesHypothesizedReportedAndSupported() {
        assertThat(EvidenceLevel.of(
                        report(facts("UNDETERMINED", VerificationReport.StepSupport.HYPOTHETICAL), List.of(), PASS)))
                .isEqualTo(EvidenceLevel.HYPOTHESIZED);
        assertThat(EvidenceLevel.of(report(
                        facts("UNDETERMINED", VerificationReport.StepSupport.HYPOTHETICAL),
                        List.of(claim(EvidenceDimensions.AssertionMode.EXPLICIT)),
                        PASS)))
                .isEqualTo(EvidenceLevel.REPORTED);
        assertThat(EvidenceLevel.of(report(
                        facts("SUPPORTED", VerificationReport.StepSupport.SUPPORTED),
                        List.of(claim(EvidenceDimensions.AssertionMode.EXPLICIT)),
                        PASS)))
                .isEqualTo(EvidenceLevel.SUPPORTED);
    }

    /** XRP → Solana: Terra and Sol rejected; a re-analysis with the same claim must not flip it to ACCEPT. */
    @Test
    void earlierModelRejectStandsUntilANewClaimAppears() {
        var article = UUID.randomUUID();
        var mention = UUID.randomUUID();
        var sameClaim = report(
                facts("SUPPORTED", VerificationReport.StepSupport.PARTIALLY_SUPPORTED),
                List.of(claim(EvidenceDimensions.AssertionMode.EXPLICIT, article, mention)),
                PASS);
        var rejected = decision(sameClaim);
        var newClaim = report(
                facts("SUPPORTED", VerificationReport.StepSupport.PARTIALLY_SUPPORTED),
                List.of(
                        claim(EvidenceDimensions.AssertionMode.EXPLICIT, article, mention),
                        claim(EvidenceDimensions.AssertionMode.EXPLICIT, UUID.randomUUID(), UUID.randomUUID())),
                PASS);

        assertThat(ModelAcceptanceGate.rejectStands(Optional.of(rejected), sameClaim))
                .isTrue();
        assertThat(ModelAcceptanceGate.rejectStands(Optional.of(rejected), newClaim))
                .isFalse();
        assertThat(ModelAcceptanceGate.rejectStands(Optional.empty(), sameClaim))
                .isFalse();
    }

    private static CausalDecision decision(VerificationReport report) {
        return new CausalDecision(
                UUID.randomUUID(),
                2,
                HYPOTHESIS,
                ANALYSIS,
                UUID.randomUUID(),
                1,
                DecisionOutcome.REJECT,
                null,
                null,
                CausalDecision.Authority.LLM,
                report,
                new DecisionSupportProfile(0, 0, 0, 0, 0, 0, 0, 0, "scoring-v1"),
                List.of(ReasonCode.LLM_REJECTED),
                "verification-v1",
                "scoring-v1",
                "llm-adjudication-v3",
                ValidationFingerprint.sha256("x"),
                Instant.EPOCH,
                UUID.randomUUID());
    }

    private static VerificationReport.Facts facts(String conclusion, VerificationReport.StepSupport step) {
        return new VerificationReport.Facts(
                true,
                false,
                conclusion,
                RelationType.CONTRIBUTES_TO,
                List.of(),
                List.of(),
                List.of(),
                "OK",
                List.of(step),
                List.of(),
                false);
    }

    private static VerificationReport report(
            VerificationReport.Facts facts, List<RelationEvidenceRef> refs, CheckResult mechanism) {
        return new VerificationReport(
                HYPOTHESIS,
                ANALYSIS,
                "verification-v1",
                TemporalOutcome.TEMPORAL_INDETERMINATE,
                PASS,
                PASS,
                mechanism,
                PASS,
                PASS,
                refs,
                facts);
    }

    private static RelationEvidenceRef claim(EvidenceDimensions.AssertionMode mode) {
        return claim(mode, UUID.randomUUID(), UUID.randomUUID());
    }

    private static RelationEvidenceRef claim(EvidenceDimensions.AssertionMode mode, UUID article, UUID mention) {
        return new RelationEvidenceRef(
                HYPOTHESIS,
                ANALYSIS,
                "E1",
                UUID.randomUUID(),
                article,
                mention,
                "publisher",
                "f",
                EvidenceDimensions.Role.EXPLICIT_CAUSAL_CLAIM,
                EvidenceDimensions.Position.SUPPORTS,
                EvidenceDimensions.TargetKind.RELATION,
                "R1",
                mode,
                EvidenceDimensions.Strength.STRONG,
                ResolutionStatus.RESOLVED_EXACT);
    }
}
