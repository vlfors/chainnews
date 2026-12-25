package dev.vlfors.chainnews.validation.internal.application.scoring;

import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Random;

import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.SOURCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.SOURCE_EVIDENCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.TARGET_EVIDENCE;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.catalog;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.detail;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.hypothesis;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.link;
import static dev.vlfors.chainnews.validation.internal.ValidationFixtures.step;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupportScorerTest {
    private final AssessmentVerifier verifier = new AssessmentVerifier();
    private final SupportScorer scorer = new SupportScorer();

    @Test
    void goldenStrictCase() {
        var profile = scorer.score(verifier.verify(hypothesis(), detail().build()));

        // 0.2*1 + 0.3*1 + 0.2*0.6 + 0.1*0.5 + 0.2*1 - 0 - 0
        assertThat(profile.supportScore()).isEqualTo(0.8700000000000001);
        assertThat(profile.evidenceDiversityComponent()).isEqualTo(0.5);
        assertThat(profile.scoringPolicyVersion()).isEqualTo("causal-support-score-v1");
        assertThat(DecisionSupportProfile.SCORE_KIND).isEqualTo("POLICY_SUPPORT_SCORE");
    }

    @Test
    void goldenRiskyCase() {
        var second = ValidationFingerprint.sha256("second");
        var profile = scorer.score(verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.quality = "DEGRADED";
                            d.catalog.add(catalog(SOURCE, second, "dpa"));
                            d.steps = List.of(
                                    step(1, "SOURCE", "m1", "SUPPORTED", SOURCE_EVIDENCE),
                                    step(2, "m1", "TARGET", "HYPOTHETICAL"));
                            d.links.add(link(
                                    second,
                                    "MECHANISM_STATEMENT",
                                    "SUPPORTS",
                                    "EVENT",
                                    "SOURCE",
                                    "EXPLICIT",
                                    "STRONG"));
                            d.links.add(link(
                                    TARGET_EVIDENCE,
                                    "CONTEXT_ONLY",
                                    "CONTRADICTS",
                                    "RELATION",
                                    "RELATION",
                                    "IMPLICIT",
                                    "WEAK"));
                            d.alternatives.add(new AssessmentDetail.Alternative("Demand", List.of(), "HIGHER"));
                        })
                        .build()));

        assertThat(profile.mechanismComponent()).isEqualTo(0.5);
        assertThat(profile.supportingEvidenceComponent()).isEqualTo(1.0);
        assertThat(profile.evidenceDiversityComponent()).isEqualTo(1.0);
        assertThat(profile.qualityComponent()).isEqualTo(0.5);
        assertThat(profile.counterEvidenceRisk()).isEqualTo(0.25);
        assertThat(profile.alternativeCauseRisk()).isEqualTo(1.0);
        // The v1 formula rounds at each addition and subtraction in this order.
        assertThat(profile.supportScore()).isEqualTo(0.5499999999999999);
    }

    @Test
    void diversityStaysAtOneWithMoreThanTwoSupportingPublishers() {
        var report = verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            for (var publisher : List.of("dpa", "afp")) {
                                var evidenceId = ValidationFingerprint.sha256(publisher);
                                d.catalog.add(catalog(SOURCE, evidenceId, publisher));
                                d.links.add(link(
                                        evidenceId,
                                        "MECHANISM_STATEMENT",
                                        "SUPPORTS",
                                        "EVENT",
                                        "SOURCE",
                                        "EXPLICIT",
                                        "MODERATE"));
                            }
                        })
                        .build());

        assertThat(AssessmentVerifier.supportingPublishers(report.evidenceRefs()))
                .containsOnlyKeys("ap", "dpa", "afp");
        assertThat(scorer.score(report).evidenceDiversityComponent()).isEqualTo(1.0);
    }

    @Test
    void emptyChainAndIncompatibleTimeScoreZeroComponentsAndClampAtZero() {
        var profile = scorer.score(verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.conclusion = "NOT_SUPPORTED";
                            d.recommendedType = null;
                            d.steps.clear();
                            d.links.clear();
                            d.links.add(link(
                                    TARGET_EVIDENCE,
                                    "CONTEXT_ONLY",
                                    "CONTRADICTS",
                                    "RELATION",
                                    "RELATION",
                                    "EXPLICIT",
                                    "STRONG"));
                            d.alternatives.add(new AssessmentDetail.Alternative("Demand", List.of(), "HIGHER"));
                            d.quality = "DEGRADED";
                            d.sourceStart = Instant.parse("2026-03-10T00:00:00Z");
                            d.sourceEnd = Instant.parse("2026-03-11T00:00:00Z");
                            d.temporalRelation = "AFTER";
                            d.temporalPlausibility = "INCOMPATIBLE";
                        })
                        .build()));

        assertThat(profile.temporalComponent()).isZero();
        assertThat(profile.mechanismComponent()).isZero();
        assertThat(profile.supportScore()).isZero();
    }

    @RepeatedTest(25)
    void everyComponentAndTheScoreStayWithinTheUnitInterval() {
        var random = new Random();
        var strengths = List.of("WEAK", "MODERATE", "STRONG");
        var plausibility = List.of("LOWER", "UNKNOWN", "COMPARABLE", "HIGHER");
        var profile = scorer.score(verifier.verify(
                hypothesis(),
                detail().with(d -> {
                            d.quality = random.nextBoolean() ? "PASSED" : "DEGRADED";
                            d.links.add(link(
                                    TARGET_EVIDENCE,
                                    "CONTEXT_ONLY",
                                    random.nextBoolean() ? "WEAKENS" : "SUPPORTS",
                                    "RELATION",
                                    "RELATION",
                                    "EXPLICIT",
                                    strengths.get(random.nextInt(3))));
                            d.alternatives.add(new AssessmentDetail.Alternative(
                                    "x", List.of(), plausibility.get(random.nextInt(4))));
                        })
                        .build()));

        for (var value : new double[] {
            profile.temporalComponent(),
            profile.mechanismComponent(),
            profile.supportingEvidenceComponent(),
            profile.evidenceDiversityComponent(),
            profile.qualityComponent(),
            profile.counterEvidenceRisk(),
            profile.alternativeCauseRisk(),
            profile.supportScore()
        }) {
            assertThat(value).isBetween(0.0, 1.0);
        }
    }

    @Test
    void nonFiniteValuesAreRejected() {
        assertThatThrownBy(() -> SupportScorer.clamp(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecisionSupportProfile(1, 1, 1, 1, 1, 0, 0, Double.POSITIVE_INFINITY, "v"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
