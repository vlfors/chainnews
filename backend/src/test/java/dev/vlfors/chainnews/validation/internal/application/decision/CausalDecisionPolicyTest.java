package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.ValidationFixtures;
import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.scoring.SupportScorer;
import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.SOURCE_EVIDENCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.TARGET_EVIDENCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.SOURCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.TARGET;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.claimCatalog;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.detail;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.hypothesis;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.link;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.relationClaim;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.step;
import static org.assertj.core.api.Assertions.assertThat;

class CausalDecisionPolicyTest {
    private final AssessmentVerifier verifier = new AssessmentVerifier();
    private final CausalDecisionPolicy policy = new CausalDecisionPolicy();

    @Test
    void onlyTheStrictSupportedContributionIsAccepted() {
        var verdict = decide(detail());

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(verdict.acceptedRelationType()).isEqualTo(RelationType.CONTRIBUTES_TO);
        assertThat(verdict.reasonCodes())
                .containsExactly(
                        ReasonCode.ACCEPTED_CONTRIBUTION_SUPPORTED,
                        ReasonCode.TEMPORAL_CONFIRMED,
                        ReasonCode.COUNTER_EVIDENCE_NOT_FOUND);
    }

    @Test
    void removingOnlyTheCanonicalTypeDoesNotChangeTheSemanticVerdict() {
        var mapped = decide(detail());
        var unmapped = decide(detail().with(d -> d.sourceEventType = "UNMAPPED:NET_OUTFLOW"));

        assertThat(unmapped.outcome()).isEqualTo(mapped.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(unmapped.acceptedRelationType()).isEqualTo(mapped.acceptedRelationType());
        assertThat(unmapped.reasonCodes()).isEqualTo(mapped.reasonCodes());
    }

    static Stream<Arguments> decisionTable() {
        return Stream.of(
                row(
                        "v1 contract",
                        d -> d.contractVersion = 1,
                        DecisionOutcome.DEFER,
                        ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED),
                row(
                        "v1 contract wins over temporal rejection",
                        d -> {
                            d.contractVersion = 1;
                            d.temporalRelation = "AFTER";
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED),
                row(
                        "unknown conclusion enum",
                        d -> d.conclusion = "PLAUSIBLE",
                        DecisionOutcome.DEFER,
                        ReasonCode.ASSESSMENT_CONTRACT_UNSUPPORTED),
                row(
                        "unknown upstream code defers before reject",
                        d -> {
                            d.conclusion = "NOT_SUPPORTED";
                            d.recommendedType = null;
                            d.reasonCodes = List.of("IMPLAUSIBLE", "BRAND_NEW");
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.UNKNOWN_UPSTREAM_CODE),
                row(
                        "temporally incompatible",
                        ValidationFixturesTables::afterTarget,
                        DecisionOutcome.REJECT,
                        ReasonCode.TEMPORAL_INCOMPATIBLE),
                row(
                        "not supported implausible",
                        d -> {
                            d.conclusion = "NOT_SUPPORTED";
                            d.recommendedType = null;
                            d.reasonCodes = List.of("IMPLAUSIBLE");
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.INSUFFICIENT_EVIDENCE),
                row(
                        "not supported only insufficient",
                        d -> {
                            d.conclusion = "NOT_SUPPORTED";
                            d.recommendedType = null;
                            d.reasonCodes = List.of("INSUFFICIENT_EVIDENCE");
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.INSUFFICIENT_EVIDENCE),
                row(
                        "unverified temporal claim",
                        d -> {
                            d.conclusion = "NOT_SUPPORTED";
                            d.recommendedType = null;
                            d.reasonCodes = List.of("TEMPORAL_INCOMPATIBLE");
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.UNDETERMINED_REQUIRES_REVIEW),
                row(
                        "undetermined",
                        d -> d.conclusion = "UNDETERMINED",
                        DecisionOutcome.DEFER,
                        ReasonCode.UNDETERMINED_REQUIRES_REVIEW),
                row("contested", d -> d.conclusion = "CONTESTED", DecisionOutcome.DEFER, ReasonCode.CONTESTED),
                row(
                        "missing recommended type",
                        d -> {
                            d.conclusion = "UNDETERMINED";
                            d.recommendedType = null;
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.RECOMMENDED_TYPE_MISSING),
                row(
                        "degraded quality",
                        d -> d.quality = "DEGRADED",
                        DecisionOutcome.DEFER,
                        ReasonCode.QUALITY_DEGRADED),
                row(
                        "indeterminate temporal",
                        d -> {
                            d.targetStart = d.sourceStart;
                            d.targetEnd = d.sourceEnd;
                            d.temporalRelation = "INDETERMINATE";
                            d.temporalPlausibility = "INDETERMINATE";
                            d.temporalGapSeconds = null;
                            d.temporalReasonCodes = List.of("OVERLAPPING_RANGES");
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.TEMPORAL_INDETERMINATE),
                row(
                        "temporal mismatch with stage 2",
                        d -> d.temporalRelation = "OVERLAPS",
                        DecisionOutcome.DEFER,
                        ReasonCode.TEMPORAL_ASSESSMENT_MISMATCH),
                row(
                        "invented evidence",
                        d -> d.links.add(relationClaim(ValidationFingerprint.sha256("x"))),
                        DecisionOutcome.DEFER,
                        ReasonCode.EVIDENCE_MISSING),
                row(
                        "baseline evidence",
                        d -> d.sourceBaseline = true,
                        DecisionOutcome.DEFER,
                        ReasonCode.EVIDENCE_BASELINE_NOT_STRICT),
                row(
                        "partial step",
                        d -> d.steps.set(0, step(1, "SOURCE", "TARGET", "PARTIALLY_SUPPORTED", SOURCE_EVIDENCE)),
                        DecisionOutcome.DEFER,
                        ReasonCode.MECHANISM_NOT_FULLY_GROUNDED),
                row(
                        "contested step",
                        d -> d.steps.set(0, step(1, "SOURCE", "TARGET", "CONTESTED", SOURCE_EVIDENCE)),
                        DecisionOutcome.DEFER,
                        ReasonCode.CONTESTED),
                row(
                        "implicit relation claim",
                        d -> d.links.set(
                                0,
                                link(
                                        SOURCE_EVIDENCE,
                                        "EXPLICIT_CAUSAL_CLAIM",
                                        "SUPPORTS",
                                        "RELATION",
                                        "RELATION",
                                        "IMPLICIT",
                                        "STRONG")),
                        DecisionOutcome.DEFER,
                        ReasonCode.RELATION_CLAIM_MISSING),
                row(
                        "explicit claim that contradicts",
                        d -> d.links.set(
                                0,
                                link(
                                        SOURCE_EVIDENCE,
                                        "EXPLICIT_CAUSAL_CLAIM",
                                        "CONTRADICTS",
                                        "RELATION",
                                        "RELATION",
                                        "EXPLICIT",
                                        "WEAK")),
                        DecisionOutcome.DEFER,
                        ReasonCode.RELATION_CLAIM_MISSING),
                row(
                        "weak relation claim",
                        d -> d.links.set(
                                0,
                                link(
                                        SOURCE_EVIDENCE,
                                        "EXPLICIT_CAUSAL_CLAIM",
                                        "SUPPORTS",
                                        "RELATION",
                                        "RELATION",
                                        "EXPLICIT",
                                        "WEAK")),
                        DecisionOutcome.DEFER,
                        ReasonCode.RELATION_CLAIM_MISSING),
                row(
                        "material counter evidence",
                        d -> d.links.add(link(
                                TARGET_EVIDENCE,
                                "CONTEXT_ONLY",
                                "WEAKENS",
                                "RELATION",
                                "RELATION",
                                "EXPLICIT",
                                "MODERATE")),
                        DecisionOutcome.DEFER,
                        ReasonCode.COUNTER_EVIDENCE_MATERIAL),
                row(
                        "comparable alternative",
                        d -> d.alternatives.add(new AssessmentDetail.Alternative("Demand", List.of(), "COMPARABLE")),
                        DecisionOutcome.DEFER,
                        ReasonCode.ALTERNATIVE_CAUSE_MATERIAL),
                row(
                        "blocking uncertainty",
                        d -> d.uncertaintyCodes.add("CONFOUNDER_POSSIBLE"),
                        DecisionOutcome.DEFER,
                        ReasonCode.BLOCKING_UNCERTAINTY),
                row(
                        "missing grounded context",
                        d -> {
                            d.conclusion = "UNDETERMINED";
                            d.recommendedType = null;
                            d.reasonCodes = List.of("MISSING_GROUNDED_CONTEXT");
                            d.steps.clear();
                            d.links.clear();
                            d.quality = "DETERMINISTIC";
                        },
                        DecisionOutcome.DEFER,
                        ReasonCode.MISSING_GROUNDED_CONTEXT));
    }

    @Test
    void fullyGroundedCausesCanBeFinalAfterLuna() {
        var verdict = decide(detail().with(d -> d.recommendedType = "CAUSES"));
        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(verdict.acceptedRelationType()).isEqualTo(RelationType.CAUSES);
    }

    @Test
    void materialRelationContradictionCanRejectAfterLuna() {
        var verdict = decide(detail().with(d -> {
            d.conclusion = "NOT_SUPPORTED";
            d.recommendedType = null;
            d.links.clear();
            d.steps.clear();
            d.links.add(
                    link(TARGET_EVIDENCE, "CONTEXT_ONLY", "CONTRADICTS", "RELATION", "RELATION", "EXPLICIT", "STRONG"));
        }));

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.REJECT);
        assertThat(verdict.reasonCodes()).containsExactly(ReasonCode.COUNTER_EVIDENCE_MATERIAL);
    }

    @Test
    void implicitlyGroundedPairCanFinishAtLunaWithoutARelationClaim() {
        var detail = detail().with(d -> {
                    d.links.clear();
                    d.links.add(link(
                            ValidationFixtures.SOURCE_EVIDENCE,
                            "MECHANISM_STATEMENT",
                            "SUPPORTS",
                            "MECHANISM_STEP",
                            "s1",
                            "IMPLICIT",
                            "STRONG"));
                    d.links.add(link(
                            ValidationFixtures.TARGET_EVIDENCE,
                            "MECHANISM_STATEMENT",
                            "SUPPORTS",
                            "MECHANISM_STEP",
                            "s1",
                            "IMPLICIT",
                            "STRONG"));
                    d.steps.set(
                            0,
                            step(
                                    1,
                                    "SOURCE",
                                    "TARGET",
                                    "SUPPORTED",
                                    ValidationFixtures.SOURCE_EVIDENCE,
                                    ValidationFixtures.TARGET_EVIDENCE));
                })
                .build();
        var report = verifier.verify(hypothesis(), detail);
        assertThat(policy.decide(report, SOURCE, TARGET).outcome()).isEqualTo(DecisionOutcome.ACCEPT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisionTable")
    void decisionTable(
            String name, Consumer<ValidationFixtures.Detail> change, DecisionOutcome outcome, ReasonCode reason) {
        var verdict = decide(detail().with(change));

        assertThat(verdict.outcome()).isEqualTo(outcome);
        assertThat(verdict.reasonCodes()).contains(reason);
        assertThat(verdict.acceptedRelationType()).isNull();
    }

    @Test
    void unsupportedImplausibleHypothesisDefersInsteadOfAPolicyReject() {
        var verdict = decide(detail().with(d -> {
            d.conclusion = "NOT_SUPPORTED";
            d.recommendedType = null;
            d.reasonCodes = List.of("IMPLAUSIBLE");
        }));

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(verdict.reasonCodes())
                .contains(ReasonCode.INSUFFICIENT_EVIDENCE)
                .doesNotContain(ReasonCode.IMPLAUSIBLE);
    }

    @Test
    void explicitArticleClaimFixesOrderTheDatesCannotProve() {
        var verdict = decide(detail().with(ValidationFixturesTables::sameDay)
                .with(d -> withArticleClaim(d, SOURCE, TARGET, "EXPLICIT", false)));

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(verdict.acceptedRelationType()).isEqualTo(RelationType.CONTRIBUTES_TO);
        assertThat(verdict.reasonCodes())
                .contains(ReasonCode.TEMPORAL_ORDER_FROM_RELATION_CLAIM)
                .doesNotContain(ReasonCode.TEMPORAL_CONFIRMED, ReasonCode.TEMPORAL_INDETERMINATE);
    }

    @Test
    void explicitArticleClaimAlsoCoversUnknownTime() {
        var verdict = decide(detail().with(ValidationFixturesTables::unknownTargetTime)
                .with(d -> withArticleClaim(d, SOURCE, TARGET, "EXPLICIT", false)));

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(verdict.reasonCodes()).contains(ReasonCode.TEMPORAL_ORDER_FROM_RELATION_CLAIM);
    }

    static Stream<Arguments> claimsThatDoNotFixOrder() {
        return Stream.of(
                Arguments.of("implied claim", (Consumer<ValidationFixtures.Detail>)
                        d -> withArticleClaim(d, SOURCE, TARGET, "IMPLIED", false)),
                Arguments.of("hedged claim", (Consumer<ValidationFixtures.Detail>)
                        d -> withArticleClaim(d, SOURCE, TARGET, "EXPLICIT", true)),
                Arguments.of("unknown stored kind", (Consumer<ValidationFixtures.Detail>)
                        d -> withArticleClaim(d, SOURCE, TARGET, null, null)),
                Arguments.of("reverse direction", (Consumer<ValidationFixtures.Detail>)
                        d -> withArticleClaim(d, TARGET, SOURCE, "EXPLICIT", false)),
                Arguments.of("mention cited as claim", (Consumer<ValidationFixtures.Detail>) d -> {}));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("claimsThatDoNotFixOrder")
    void onlyAnExplicitUnhedgedForwardArticleClaimFixesOrder(String name, Consumer<ValidationFixtures.Detail> claim) {
        var verdict = decide(detail().with(ValidationFixturesTables::sameDay).with(claim));

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(verdict.reasonCodes()).contains(ReasonCode.TEMPORAL_INDETERMINATE);
    }

    @Test
    void explicitArticleClaimDoesNotOverrideAProvenContradictionOrOtherBlockers() {
        var contradicted = decide(detail().with(ValidationFixturesTables::afterTarget)
                .with(d -> withArticleClaim(d, SOURCE, TARGET, "EXPLICIT", false)));
        var uncertain = decide(detail().with(ValidationFixturesTables::sameDay)
                .with(d -> withArticleClaim(d, SOURCE, TARGET, "EXPLICIT", false))
                .with(d -> d.uncertaintyCodes.add("CONFOUNDER_POSSIBLE")));

        assertThat(contradicted.outcome()).isEqualTo(DecisionOutcome.REJECT);
        assertThat(contradicted.reasonCodes()).containsExactly(ReasonCode.TEMPORAL_INCOMPATIBLE);
        assertThat(uncertain.outcome()).isEqualTo(DecisionOutcome.DEFER);
        assertThat(uncertain.reasonCodes())
                .contains(ReasonCode.BLOCKING_UNCERTAINTY)
                .doesNotContain(ReasonCode.TEMPORAL_INDETERMINATE);
    }

    /** Replaces the mention cited as a relation claim by a stored article claim of {@code cause -> effect}. */
    private static void withArticleClaim(
            ValidationFixtures.Detail d, UUID cause, UUID effect, String claimKind, Boolean hedged) {
        var claimEvidence = ValidationFingerprint.sha256("evidence|claim");
        d.catalog.add(claimCatalog(claimEvidence, cause, effect, claimKind, hedged));
        d.links.set(0, relationClaim(claimEvidence));
    }

    @Test
    void unknownAlternativeIsANonBlockingWarning() {
        var verdict = decide(detail().with(
                        d -> d.alternatives.add(new AssessmentDetail.Alternative("Other", List.of(), "UNKNOWN"))));

        assertThat(verdict.outcome()).isEqualTo(DecisionOutcome.ACCEPT);
        assertThat(verdict.reasonCodes()).contains(ReasonCode.ALTERNATIVE_CAUSE_UNKNOWN);
    }

    @Test
    void neitherConfidenceNorScoreCanAcceptAnUnsupportedAssessment() {
        var undetermined = detail().with(d -> d.conclusion = "UNDETERMINED");
        var report = verifier.verify(hypothesis(), undetermined.build());

        assertThat(new SupportScorer().score(report).supportScore()).isGreaterThan(0.8);
        assertThat(policy.decide(report).outcome()).isEqualTo(DecisionOutcome.DEFER);
    }

    private CausalDecisionPolicy.Verdict decide(ValidationFixtures.Detail detail) {
        return policy.decide(verifier.verify(hypothesis(), detail.build()));
    }

    private static Arguments row(
            String name, Consumer<ValidationFixtures.Detail> change, DecisionOutcome outcome, ReasonCode reason) {
        return Arguments.of(name, change, outcome, reason);
    }

    /** Named fixture changes reused by the table. */
    static final class ValidationFixturesTables {
        /** Cause and effect share one day: the dates cannot order them. */
        static void sameDay(ValidationFixtures.Detail d) {
            d.targetStart = d.sourceStart;
            d.targetEnd = d.sourceEnd;
            d.temporalRelation = "INDETERMINATE";
            d.temporalPlausibility = "INDETERMINATE";
            d.temporalGapSeconds = null;
            d.temporalReasonCodes = List.of("OVERLAPPING_RANGES");
        }

        static void unknownTargetTime(ValidationFixtures.Detail d) {
            d.targetStart = null;
            d.targetEnd = null;
            d.targetGranularity = "UNKNOWN";
            d.temporalRelation = "INDETERMINATE";
            d.temporalPlausibility = "INDETERMINATE";
            d.temporalGapSeconds = null;
            d.temporalReasonCodes = List.of("UNKNOWN_TIME");
        }

        static void afterTarget(ValidationFixtures.Detail d) {
            d.sourceStart = Instant.parse("2026-03-10T00:00:00Z");
            d.sourceEnd = Instant.parse("2026-03-11T00:00:00Z");
            d.temporalRelation = "AFTER";
            d.temporalPlausibility = "INCOMPATIBLE";
            d.temporalGapSeconds = null;
            d.temporalReasonCodes = List.of("SOURCE_STARTS_AFTER_TARGET");
        }
    }
}
