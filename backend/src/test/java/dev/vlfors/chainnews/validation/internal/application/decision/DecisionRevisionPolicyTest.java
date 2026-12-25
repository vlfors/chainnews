package dev.vlfors.chainnews.validation.internal.application.decision;

import dev.vlfors.chainnews.validation.internal.application.port.AssessmentDetail;
import dev.vlfors.chainnews.validation.internal.application.scoring.SupportScorer;
import dev.vlfors.chainnews.validation.internal.application.verification.AssessmentVerifier;
import dev.vlfors.chainnews.validation.internal.domain.CausalDecision;
import dev.vlfors.chainnews.validation.internal.domain.CheckResult;
import dev.vlfors.chainnews.validation.internal.domain.DecisionOutcome;
import dev.vlfors.chainnews.validation.internal.domain.DecisionSupportProfile;
import dev.vlfors.chainnews.validation.internal.domain.ReasonCode;
import dev.vlfors.chainnews.validation.internal.domain.RelationType;
import dev.vlfors.chainnews.validation.internal.domain.RevisionReason;
import dev.vlfors.chainnews.validation.internal.domain.TemporalOutcome;
import dev.vlfors.chainnews.validation.internal.domain.ValidationFingerprint;
import dev.vlfors.chainnews.validation.internal.domain.VerificationReport;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** REL-59: what justifies replacing a final decision of a pair. */
class DecisionRevisionPolicyTest {
    private static final UUID SOURCE = new UUID(0, 1);
    private static final UUID TARGET = new UUID(0, 2);
    private static final UUID RIVAL = new UUID(0, 3);
    private static final UUID ARTICLE = new UUID(0, 10);
    private static final UUID MENTION = new UUID(0, 11);

    @Test
    void groupReanalysisWithTheSamePairIsNoReason() {
        var before = detail("fs", List.of(claim(ARTICLE, MENTION)), List.of(), 2, "causal-temporal-v1");
        var again = detail("fs", List.of(claim(ARTICLE, MENTION)), List.of(), 2, "causal-temporal-v1");

        assertThat(DecisionRevisionPolicy.reasons(accepted(), before, again)).isEmpty();
    }

    @Test
    void changedFactsOrANewClaimSourceIsNewEvidence() {
        var before = detail("fs", List.of(claim(ARTICLE, MENTION)), List.of(), 2, "causal-temporal-v1");

        assertThat(DecisionRevisionPolicy.reasons(
                        accepted(),
                        before,
                        detail("fs-changed", List.of(claim(ARTICLE, MENTION)), List.of(), 2, "causal-temporal-v1")))
                .containsExactly(RevisionReason.NEW_EVIDENCE);
        assertThat(DecisionRevisionPolicy.reasons(
                        accepted(),
                        before,
                        detail(
                                "fs",
                                List.of(claim(ARTICLE, MENTION), claim(new UUID(0, 20), new UUID(0, 21))),
                                List.of(),
                                2,
                                "causal-temporal-v1")))
                .containsExactly(RevisionReason.NEW_EVIDENCE);
    }

    @Test
    void aMaterialAlternativeFromANewEventChangesAlternativesButALowOneDoesNot() {
        var before = detail("fs", List.of(), List.of(), 2, "causal-temporal-v1");

        assertThat(DecisionRevisionPolicy.reasons(
                        accepted(),
                        before,
                        detail(
                                "fs",
                                List.of(rival()),
                                List.of(new AssessmentDetail.Alternative("rival", List.of("R1"), "COMPARABLE")),
                                2,
                                "causal-temporal-v1")))
                .containsExactly(RevisionReason.ALTERNATIVES_CHANGED);
        assertThat(DecisionRevisionPolicy.reasons(
                        accepted(),
                        before,
                        detail(
                                "fs",
                                List.of(rival()),
                                List.of(new AssessmentDetail.Alternative("rival", List.of("R1"), "LOWER")),
                                2,
                                "causal-temporal-v1")))
                .isEmpty();
    }

    @Test
    void anotherContractOrTemporalPolicyIsARulesChange() {
        var before = detail("fs", List.of(), List.of(), 2, "causal-temporal-v1");

        assertThat(DecisionRevisionPolicy.reasons(
                        accepted(), before, detail("fs", List.of(), List.of(), 2, "causal-temporal-v2")))
                .containsExactly(RevisionReason.RULES_CHANGED);
        assertThat(DecisionRevisionPolicy.finalDecision(accepted())).isTrue();
    }

    private static CausalDecision accepted() {
        var pass = new CheckResult(CheckResult.Verdict.PASS, List.of());
        var report = new VerificationReport(
                new UUID(0, 9),
                new UUID(0, 8),
                AssessmentVerifier.VERSION,
                TemporalOutcome.TEMPORAL_CONFIRMED,
                pass,
                pass,
                pass,
                pass,
                pass,
                List.of(),
                VerificationReport.Facts.unsupported());
        return new CausalDecision(
                UUID.randomUUID(),
                1,
                new UUID(0, 9),
                new UUID(0, 8),
                UUID.randomUUID(),
                1,
                DecisionOutcome.ACCEPT,
                RelationType.CONTRIBUTES_TO,
                RelationType.CONTRIBUTES_TO,
                CausalDecision.Authority.POLICY,
                report,
                new DecisionSupportProfile(0, 0, 0, 0, 0, 0, 0, 0, SupportScorer.VERSION),
                List.of(ReasonCode.ACCEPTED_CONTRIBUTION_SUPPORTED),
                AssessmentVerifier.VERSION,
                SupportScorer.VERSION,
                CausalDecisionPolicy.VERSION,
                ValidationFingerprint.sha256("x"),
                Instant.EPOCH);
    }

    private static AssessmentDetail.CatalogEvidence claim(UUID article, UUID mention) {
        return new AssessmentDetail.CatalogEvidence(
                SOURCE,
                "C-" + mention,
                mention,
                article,
                "pub",
                "p",
                1,
                false,
                Instant.EPOCH,
                "claim",
                AssessmentDetail.CatalogEvidence.RELATION_CLAIM,
                UUID.randomUUID(),
                SOURCE,
                TARGET,
                "EXPLICIT",
                false);
    }

    private static AssessmentDetail.CatalogEvidence rival() {
        return new AssessmentDetail.CatalogEvidence(
                RIVAL,
                "R1",
                UUID.randomUUID(),
                UUID.randomUUID(),
                "pub",
                "p",
                1,
                false,
                Instant.EPOCH,
                "rival event",
                "MENTION",
                null,
                null,
                null,
                null,
                null);
    }

    private static AssessmentDetail detail(
            String sourceFacts,
            List<AssessmentDetail.CatalogEvidence> extra,
            List<AssessmentDetail.Alternative> alternatives,
            int contract,
            String temporalPolicy) {
        var catalog = new ArrayList<AssessmentDetail.CatalogEvidence>();
        catalog.add(new AssessmentDetail.CatalogEvidence(
                TARGET,
                "T1",
                UUID.randomUUID(),
                UUID.randomUUID(),
                "pub",
                "p",
                1,
                false,
                Instant.EPOCH,
                "target",
                "MENTION",
                null,
                null,
                null,
                null,
                null));
        catalog.addAll(extra);
        var start = Instant.parse("2026-01-10T00:00:00Z");
        return new AssessmentDetail(
                contract,
                UUID.randomUUID(),
                new UUID(0, 9),
                "INFLUENCE",
                UUID.randomUUID(),
                1,
                "eval",
                UUID.randomUUID(),
                1,
                SOURCE,
                TARGET,
                new AssessmentDetail.EventSnapshot(
                        SOURCE,
                        1,
                        sourceFacts,
                        "STRIKE",
                        start,
                        start.plusSeconds(86_400),
                        "DAY",
                        "OCCURRED",
                        1,
                        false),
                new AssessmentDetail.EventSnapshot(
                        TARGET, 1, "ft", "PRICE", start, start.plusSeconds(86_400), "DAY", "OCCURRED", 1, false),
                "input",
                "context",
                new AssessmentDetail.Temporal("BEFORE", "COMPATIBLE", 1L, List.of(), temporalPolicy),
                "CONTRIBUTES_TO",
                "SUPPORTED",
                List.of(),
                0.6,
                List.of(),
                List.of(),
                alternatives,
                List.of(),
                List.of(),
                catalog,
                "PASSED",
                Instant.EPOCH);
    }
}
