package dev.vlfors.chainnews;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkV2ScoreTest {
    @Test
    void acceptedObservationWithoutChannelIsReportedAsUnattributed() {
        var set = json.readTree("""
                {"version":"causal-benchmark-v6","articles":[],"pairs":[
                  {"id":"P1","label":"SUPPORTED","expectedDecision":"ACCEPT","legacyLabel":"CAUSAL"}
                ]}
                """);
        var observation = new CausalBenchmarkV2Score.Observation(
                "P1", null, 1, false, "ACCEPT", "SUPPORTED", false, "REVIEWED", "COMPLETE", "LUNA", 0.1);

        var score = CausalBenchmarkV2Score.score(set, List.of(observation));

        assertThat(score.get("decisionPrecision"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("byChannel", Map.of("UNATTRIBUTED", 1));
    }

    @Test
    void v6GateUsesFinalDecisionsAndRequiresAllFourImplicitMechanisms() {
        var dataset = ScriptedBenchmarkChat.readSet();
        var observations = new ArrayList<CausalBenchmarkV2Score.Observation>();
        for (var pair : dataset.path("pairs")) {
            var mode = pair.path("inferenceMode").asString();
            var decision = switch (pair.path("expectedDecision").asString()) {
                case "ACCEPT" -> "ACCEPT";
                case "DEFER" -> "DEFER";
                default -> "ABSENT";
            };
            var implicit = "IMPLICIT_MECHANISM".equals(mode);
            observations.add(new CausalBenchmarkV2Score.Observation(
                    pair.path("id").asString(),
                    implicit ? "IMPACT_EXPOSURE" : "UNION",
                    "HARD_NEGATIVE".equals(mode) ? null : 1,
                    false,
                    decision,
                    pair.path("evidenceLevel").asString(null),
                    false,
                    "HARD_NEGATIVE".equals(mode) ? "NO_CANDIDATE" : "REVIEWED",
                    "COMPLETE",
                    null,
                    0.0,
                    true,
                    pair.path("explicitEndToEndClaim").asBoolean(false),
                    "source",
                    "target",
                    pair.path("explicitEndToEndClaim").asBoolean(false),
                    true,
                    false,
                    0,
                    implicit));
        }

        var score = CausalBenchmarkV2Score.score(dataset, observations);
        CausalBenchmarkV2Score.applyStrictQualityGate(score);

        assertThat(score).containsEntry("gatePass", true);
        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Object>) score.get("stageMetrics");
        assertThat(metrics.get("strictEndToEndAccuracy"))
                .isEqualTo(Map.of("correct", 10, "total", 10, "fraction", "10/10", "ratio", 1.0));
        assertThat(metrics.get("finalDecisionCompletion"))
                .isEqualTo(Map.of("correct", 8, "total", 10, "fraction", "8/10", "ratio", 0.8));
        assertThat(metrics.get("implicitDiscoveryRecall"))
                .isEqualTo(Map.of("correct", 4, "total", 4, "fraction", "4/4", "ratio", 1.0));
        assertThat(metrics.get("implicitPathCandidateRecall"))
                .isEqualTo(Map.of("correct", 4, "total", 4, "fraction", "4/4", "ratio", 1.0));
        assertThat(metrics.get("implicitMechanismAssemblyRecall"))
                .isEqualTo(Map.of("correct", 4, "total", 4, "fraction", "4/4", "ratio", 1.0));
        assertThat(metrics.get("implicitFinalDecisionRecall"))
                .isEqualTo(Map.of("correct", 4, "total", 4, "fraction", "4/4", "ratio", 1.0));

        var weakened = new ArrayList<>(observations);
        var lost = weakened.getFirst();
        weakened.set(
                0,
                new CausalBenchmarkV2Score.Observation(
                        lost.pairId(),
                        lost.channel(),
                        lost.rank(),
                        lost.junk(),
                        "DEFER",
                        lost.evidenceLevel(),
                        false,
                        "REVIEWED",
                        "MECHANISM_MISSING",
                        null,
                        0.0,
                        true,
                        false,
                        "source",
                        "target",
                        false,
                        true,
                        false,
                        0));
        var failed = CausalBenchmarkV2Score.score(dataset, weakened);
        CausalBenchmarkV2Score.applyStrictQualityGate(failed);
        assertThat(failed).containsEntry("gatePass", false);
        assertThat(failed.get("gateFailures"))
                .asList()
                .contains("IMPLICIT_FINAL_DECISION_RECALL:3/4<4/4", "MINIMUM_STAGE_COMPLETION:9/10<10/10");

        var candidateOnly = new ArrayList<>(observations);
        var unresolved = candidateOnly.get(6);
        candidateOnly.set(
                6,
                new CausalBenchmarkV2Score.Observation(
                        unresolved.pairId(),
                        unresolved.channel(),
                        unresolved.rank(),
                        unresolved.junk(),
                        "ABSENT",
                        unresolved.evidenceLevel(),
                        false,
                        "CANDIDATE",
                        "CANDIDATE_ONLY",
                        unresolved.tier(),
                        unresolved.costUsd(),
                        true,
                        false,
                        unresolved.causeEventId(),
                        unresolved.effectEventId(),
                        false,
                        true,
                        false,
                        0));
        var candidateOnlyScore = CausalBenchmarkV2Score.score(dataset, candidateOnly);
        CausalBenchmarkV2Score.applyStrictQualityGate(candidateOnlyScore);
        assertThat(candidateOnlyScore).containsEntry("gatePass", false);
        assertThat(candidateOnlyScore.get("gateFailures")).asList().contains("FINAL_DECISION_COMPLETION:7/10<8/10");

        var pathCandidateOnly = new ArrayList<>(observations);
        var implicit = pathCandidateOnly.getFirst();
        pathCandidateOnly.set(
                0,
                new CausalBenchmarkV2Score.Observation(
                        implicit.pairId(),
                        implicit.channel(),
                        implicit.rank(),
                        implicit.junk(),
                        "ACCEPT",
                        implicit.evidenceLevel(),
                        false,
                        "REVIEWED",
                        "PATH_REQUIRES_REVIEW",
                        implicit.tier(),
                        implicit.costUsd(),
                        true,
                        false,
                        "source",
                        "target",
                        false,
                        true,
                        false,
                        0,
                        true,
                        false));
        var pathCandidateOnlyScore = CausalBenchmarkV2Score.score(dataset, pathCandidateOnly);
        CausalBenchmarkV2Score.applyStrictQualityGate(pathCandidateOnlyScore);
        @SuppressWarnings("unchecked")
        var pathCandidateMetrics = (Map<String, Object>) pathCandidateOnlyScore.get("stageMetrics");
        assertThat(pathCandidateMetrics.get("implicitPathCandidateRecall"))
                .isEqualTo(Map.of("correct", 4, "total", 4, "fraction", "4/4", "ratio", 1.0));
        assertThat(pathCandidateMetrics.get("implicitMechanismAssemblyRecall"))
                .isEqualTo(Map.of("correct", 3, "total", 4, "fraction", "3/4", "ratio", 0.75));
        assertThat(pathCandidateOnlyScore).containsEntry("gatePass", false);
    }

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aMatchingRunPassesTheStructuralGateAndKeepsLegacyDisagreements() {
        var set = ScriptedBenchmarkChat.readSet();
        var observations = new ArrayList<CausalBenchmarkV2Score.Observation>();
        set.path("pairs").forEach(pair -> observations.add(matching(pair)));

        var score = CausalBenchmarkV2Score.score(set, observations);

        assertThat(score.get("gatePass")).isEqualTo(true);
        assertThat(score.get("falseAccepts")).asList().isEmpty();
        @SuppressWarnings("unchecked")
        var legacy = (Map<String, Object>) score.get("legacyVsV2");
        assertThat(legacy.get("disagreements")).asList().containsExactly("I01", "I02", "I03", "I04");
        @SuppressWarnings("unchecked")
        var discovery = (Map<String, Map<String, String>>) score.get("discovery");
        assertThat(discovery.get("UNION").get("recall@5")).isEqualTo("8/8");
        assertThat(score.get("productionThresholds")).isEqualTo(CausalBenchmarkGoldContract.IMPLICIT_VERSION);
        assertThat(score.get("goldScoringContract"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("goldPairs", 10);
    }

    @Test
    void diagnosticReportsAccuracyForEachInferenceMode() {
        var set = CausalBenchmarkSlice.implicitDiagnostic(ScriptedBenchmarkChat.readSet());
        var observations = new ArrayList<CausalBenchmarkV2Score.Observation>();
        for (var pair : set.path("pairs")) {
            ((ObjectNode) pair).put("diagnosticClass", pair.path("inferenceMode").asString());
            observations.add(matching(pair));
        }

        var score = CausalBenchmarkV2Score.score(set, observations);

        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Object>) score.get("stageMetrics");
        assertThat(metrics.get("strictEndToEndAccuracy"))
                .isEqualTo(Map.of("correct", 10, "total", 10, "fraction", "10/10", "ratio", 1.0));
        var both = Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0);
        assertThat(metrics.get("diagnosticClassAccuracy"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("IMPLICIT_MECHANISM", Map.of("correct", 4, "total", 4, "fraction", "4/4", "ratio", 1.0))
                .containsEntry("EXPLICIT_CONTROL", both)
                .containsEntry("UNCERTAIN_ALTERNATIVES", both)
                .containsEntry("HARD_NEGATIVE", both);
        assertThat(metrics.get("strictPairResults"))
                .asList()
                .allMatch(row -> ((Map<?, ?>) row).containsKey("diagnosticClass"));
    }

    @Test
    void timeoutOrAStallFailsTheCompletionGate() {
        var set = ScriptedBenchmarkChat.readSet();
        var observations = new ArrayList<CausalBenchmarkV2Score.Observation>();
        set.path("pairs").forEach(pair -> observations.add(matching(pair)));
        var scored = CausalBenchmarkV2Score.score(set, observations);

        var stalled = CausalBenchmarkV2Score.finish(new LinkedHashMap<>(scored), "STALLED");
        var timedOut = CausalBenchmarkV2Score.finish(new LinkedHashMap<>(scored), "TIMEOUT");
        var budget = CausalBenchmarkV2Score.finish(new LinkedHashMap<>(scored), "PAIR_ATTEMPT_LIMIT");
        var idle = CausalBenchmarkV2Score.finish(new LinkedHashMap<>(scored), "IDLE");

        assertThat(stalled.get("gatePass")).isEqualTo(false);
        assertThat(stalled.get("gateFailures")).asList().contains("STALLED");
        assertThat(timedOut.get("gatePass")).isEqualTo(false);
        assertThat(timedOut.get("gateFailures")).asList().contains("TIMEOUT");
        assertThat(budget.get("gateFailures")).asList().contains("PAIR_ATTEMPT_LIMIT");
        assertThat(idle.get("gatePass")).isEqualTo(true);
    }

    @Test
    void aPendingBacklogThatStopsChangingStallsBeforeTheDeadline() {
        var tracker = new BenchmarkProgress();
        assertThat(tracker.observe(7, 0, 0, true)).isEqualTo("CONTINUE");
        String decision = "CONTINUE";
        for (int poll = 0; poll < BenchmarkProgress.PLATEAU_POLLS; poll++) {
            decision = tracker.observe(7, 0, 0, false);
        }
        assertThat(decision).isEqualTo("STALLED");

        var leased = new BenchmarkProgress();
        String inFlight = "CONTINUE";
        for (int poll = 0; poll < BenchmarkProgress.PLATEAU_POLLS; poll++) {
            inFlight = leased.observe(0, 8, 0, false);
        }
        assertThat(inFlight).isEqualTo("CONTINUE");

        var idle = new BenchmarkProgress();
        String quiet = "CONTINUE";
        idle.observe(0, 0, 0, true);
        for (int poll = 0; poll < BenchmarkProgress.QUIET_POLLS; poll++) quiet = idle.observe(0, 0, 0, false);
        assertThat(quiet).isEqualTo("IDLE");
    }

    @Test
    void fanOutProgressAndQueueOnlyChurnAreDistinguished() {
        var fanOut = new BenchmarkProgress();
        assertThat(fanOut.observe(1, 0, 0, true)).isEqualTo("CONTINUE");
        // One completed producer may create several runnable downstream jobs. Material progress resets
        // the plateau even though the backlog grew.
        assertThat(fanOut.observe(5, 0, 0, true)).isEqualTo("CONTINUE");

        var queueOnlyChurn = new BenchmarkProgress();
        queueOnlyChurn.observe(1, 0, 0, true);
        String decision = "CONTINUE";
        for (int poll = 0; poll < BenchmarkProgress.PLATEAU_POLLS; poll++) {
            // Re-dirtying or reshuffling runnable work is not material progress.
            decision = queueOnlyChurn.observe(1 + poll % 2, 0, 0, false);
        }
        assertThat(decision).isEqualTo("STALLED");
    }

    @Test
    void aZeroBacklogJustBeforeTheDeadlineConfirmsIdleDuringGrace() {
        var deadline = Instant.parse("2026-11-13T14:26:39Z");
        var window = new BenchmarkWindow(deadline, Duration.ofSeconds(60));
        var progress = new BenchmarkProgress();
        var at = deadline.minusSeconds(20);
        var decision = progress.observe(0, 0, 0, true);
        assertThat(window.decide(at, decision, true, true)).isEqualTo("CONTINUE");
        String stop = "CONTINUE";
        for (int poll = 0; poll < BenchmarkProgress.QUIET_POLLS; poll++) {
            at = at.plusSeconds(10);
            decision = progress.observe(0, 0, 0, false);
            stop = window.decide(at, decision, true, false);
        }
        var outcome = window.outcome(stop);
        assertThat(stop).isEqualTo("IDLE");
        assertThat(outcome.drainedAt()).isEqualTo(deadline.minusSeconds(20));
        assertThat(outcome.idleConfirmedAt()).isEqualTo(deadline.plusSeconds(40));
        assertThat(outcome.grace()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void aBacklogAtTheDeadlineOrWorkReturningDuringGraceStaysTimeout() {
        var deadline = Instant.parse("2026-11-13T14:26:39Z");
        var occupied = new BenchmarkWindow(deadline, Duration.ofSeconds(60));
        assertThat(occupied.decide(deadline, "CONTINUE", false, false)).isEqualTo("TIMEOUT");
        assertThat(occupied.outcome("TIMEOUT").drainedAt()).isNull();

        var grace = new BenchmarkWindow(deadline, Duration.ofSeconds(60));
        assertThat(grace.decide(deadline, "CONTINUE", true, false)).isEqualTo("CONTINUE");
        assertThat(grace.decide(deadline.plusSeconds(10), "CONTINUE", false, true))
                .isEqualTo("TIMEOUT");
        var drift = new BenchmarkWindow(deadline, Duration.ofSeconds(60));
        assertThat(drift.decide(deadline, "CONTINUE", true, false)).isEqualTo("CONTINUE");
        assertThat(drift.decide(deadline.plusSeconds(10), "CONTINUE", true, true))
                .isEqualTo("TIMEOUT");

        var leased = new BenchmarkWindow(deadline, Duration.ofSeconds(60));
        assertThat(leased.decide(deadline, "CONTINUE", false, false)).isEqualTo("TIMEOUT");

        var early = new BenchmarkWindow(deadline, Duration.ofSeconds(60));
        var progress = new BenchmarkProgress();
        String idle = "CONTINUE";
        var at = deadline.minus(Duration.ofMinutes(5));
        progress.observe(0, 0, 0, true);
        for (int poll = 0; poll < BenchmarkProgress.QUIET_POLLS; poll++) {
            at = at.plusSeconds(10);
            idle = early.decide(at, progress.observe(0, 0, 0, false), true, false);
        }
        assertThat(idle).isEqualTo("IDLE");
        assertThat(early.outcome(idle).idleConfirmedAt()).isBefore(deadline);
    }

    @Test
    void anUnboundedBusinessValidationWindowWaitsThroughStallsUntilThePipelineIsIdle() {
        var window = BenchmarkWindow.unbounded(Duration.ofSeconds(60));
        var now = Instant.parse("2026-11-27T12:00:00Z");

        assertThat(window.decide(now, "STALLED", false, false)).isEqualTo("CONTINUE");
        assertThat(window.decide(now.plus(Duration.ofHours(3)), "STALLED", false, false))
                .isEqualTo("CONTINUE");
        assertThat(window.decide(now.plus(Duration.ofHours(4)), "CONTINUE", true, true))
                .isEqualTo("CONTINUE");
        assertThat(window.decide(now.plus(Duration.ofHours(4)).plusSeconds(10), "IDLE", true, false))
                .isEqualTo("IDLE");
        assertThat(window.outcome("IDLE").workDeadline()).isNull();
    }

    @Test
    void anActiveEdgeInShadowFailsTheGateAndNamesTheRelation() {
        var clear = new LinkedHashMap<String, Object>();
        clear.put("gatePass", true);
        clear.put("gateFailures", List.of());
        CausalBenchmarkV2Score.applyShadowGate(clear, 10, 10, 0, 0, List.of());
        assertThat(clear.get("gatePass")).isEqualTo(true);

        var active = new LinkedHashMap<String, Object>();
        active.put("gatePass", true);
        active.put("gateFailures", List.of());
        CausalBenchmarkV2Score.applyShadowGate(active, 10, 9, 1, 1, List.of("rel-1"));
        assertThat(active.get("gatePass")).isEqualTo(false);
        assertThat(active.get("gateFailures")).asList().contains("SHADOW_ACTIVE_EDGE:rel-1");
    }

    @Test
    void anUnexpectedShadowAcceptFailsEvenWhenNoEdgeWasActivated() {
        var score = new LinkedHashMap<String, Object>();
        score.put("gatePass", true);
        score.put("gateFailures", List.of());

        CausalBenchmarkV2Score.applyUnexpectedAcceptGate(
                score, List.of(Map.of("source", "event-a", "target", "event-b")));

        assertThat(score.get("gatePass")).isEqualTo(false);
        assertThat(score.get("gateFailures")).asList().containsExactly("UNEXPECTED_ACCEPT:event-a>event-b");
    }

    @Test
    void supportedAuxiliaryDoesNotBecomeGoldOrFailWhileUnresolvedAndFalseAcceptsStayClosed() {
        var score = new LinkedHashMap<String, Object>();
        score.put("gatePass", true);
        score.put("gateFailures", List.of());
        var supported = Map.<String, Object>of("source", "a", "target", "b");
        var unresolved = Map.<String, Object>of("source", "c", "target", "d");
        var falsePositive = Map.<String, Object>of("source", "e", "target", "f");
        var audit = new CausalBenchmarkUnexpectedAcceptedClassifier.Result(
                Map.of("outcome", "FAILED_FALSE_POSITIVES"), List.of(supported),
                List.of(unresolved), List.of(falsePositive));

        CausalBenchmarkV2Score.applyAcceptedRelationAuditGate(score, audit);

        assertThat(score.get("gatePass")).isEqualTo(false);
        assertThat(score.get("gateFailures"))
                .asList()
                .containsExactly("FALSE_POSITIVE_ACCEPT:e>f", "UNRESOLVED_UNLABELLED_ACCEPT:c>d");
    }

    @Test
    void unreconciledCostFailsTheReleaseGateButKeepsBothAmountsVisible() {
        var score = new LinkedHashMap<String, Object>();
        score.put("gatePass", true);
        score.put("gateFailures", List.of());
        score.put(
                "stageMetrics",
                Map.of(
                        "finalDecisionCompletion", Map.of("correct", 5),
                        "strictEndToEndAccuracy", Map.of("correct", 4),
                        "strictPairResults", List.of(Map.of("correct", true, "observedDecision", "PATH_CONFIRMED"))));

        CausalBenchmarkV2Score.applyCostReconciliationGate(
                score,
                Map.of(
                        "costStatus", "COST_UNVERIFIED",
                        "estimatedUsd", 0.10,
                        "providerDeltaUsd", 0.30,
                        "discrepancyUsd", 0.20));

        assertThat(score.get("gatePass")).isEqualTo(false);
        assertThat(score.get("gateFailures")).asList().containsExactly("COST_RECONCILIATION:COST_UNVERIFIED");
        assertThat(score.get("costReconciliation"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("estimatedUsd", 0.10)
                .containsEntry("providerDeltaUsd", 0.30)
                .containsEntry("discrepancyUsd", 0.20);
        assertThat(score.get("costEfficiency"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("completedDecisions", 5L)
                .containsEntry("correctGoldPairs", 4L)
                .containsEntry("acceptedPaths", 1L)
                .containsEntry("usdPerCompletedDecision", new BigDecimal("0.020000"))
                .containsEntry("usdPerCorrectGoldPair", new BigDecimal("0.025000"))
                .containsEntry("usdPerAcceptedPath", new BigDecimal("0.100000"));
    }

    @Test
    void strictReleaseGateRequiresEightOfTenAndFiveOfSixAccepts() {
        var passing = strictScore(8, 5);

        CausalBenchmarkV2Score.applyStrictQualityGate(passing);

        assertThat(passing.get("gatePass")).isEqualTo(true);
        assertThat(passing.get("gateFailures")).asList().isEmpty();

        var failing = strictScore(7, 4);

        CausalBenchmarkV2Score.applyStrictQualityGate(failing);

        assertThat(failing.get("gatePass")).isEqualTo(false);
        assertThat(failing.get("gateFailures"))
                .asList()
                .containsExactly("STRICT_END_TO_END_ACCURACY:7/10<8/10", "EXPECTED_ACCEPT_RECALL:4/6<5/6");
    }

    @Test
    void idleWithTerminalWorkOrAnUnresolvedTechnicalReviewFailsTheGate() {
        var score = new LinkedHashMap<String, Object>();
        score.put("gatePass", true);
        score.put("gateFailures", List.of());
        var technical = new LinkedHashMap<String, Object>();
        technical.put("currentFailedGroups", 10L);
        technical.put("currentFailedPairs", 105L);
        technical.put("schemaRepairExhausted", 2L);
        technical.put("latestUnresolvedTechnicalReviews", 3L);
        technical.put("currentFailureCodes", List.of("PROVIDER_TIMEOUT=62", "PROVIDER_NETWORK_UNREACHABLE=43"));
        technical.put("affectedPairs", List.of("source-1>target-1"));

        CausalBenchmarkV2Score.applyTechnicalCompletionGate(score, technical);

        assertThat(score.get("gatePass")).isEqualTo(false);
        assertThat(score.get("gateFailures"))
                .asList()
                .containsExactly(
                        "CURRENT_FAILED_GROUPS:10",
                        "CURRENT_FAILED_PAIRS:105",
                        "SCHEMA_REPAIR_EXHAUSTED:2",
                        "UNRESOLVED_TECHNICAL_REVIEWS:3");
        assertThat(score.get("technicalCompletion")).isEqualTo(technical);
    }

    @Test
    void idleWithNoTerminalOrTechnicalFailureKeepsTheGateResult() {
        var score = new LinkedHashMap<String, Object>();
        score.put("gatePass", true);
        score.put("gateFailures", List.of());
        var technical = Map.<String, Object>of(
                "currentFailedGroups", 0L,
                "schemaRepairExhausted", 0L,
                "latestUnresolvedTechnicalReviews", 0L);

        CausalBenchmarkV2Score.applyTechnicalCompletionGate(score, technical);

        assertThat(score.get("gatePass")).isEqualTo(true);
        assertThat(score.get("gateFailures")).asList().isEmpty();
    }

    @Test
    void failedPairCannotHideBehindACompletedGroupCount() {
        var score = new LinkedHashMap<String, Object>();
        score.put("gatePass", true);
        score.put("gateFailures", List.of());

        CausalBenchmarkV2Score.applyTechnicalCompletionGate(
                score,
                Map.of(
                        "currentFailedGroups", 0L,
                        "currentFailedPairs", 1L,
                        "schemaRepairExhausted", 0L,
                        "latestUnresolvedTechnicalReviews", 0L));

        assertThat(score.get("gatePass")).isEqualTo(false);
        assertThat(score.get("gateFailures")).asList().containsExactly("CURRENT_FAILED_PAIRS:1");
    }

    @Test
    void propositionLossNamesTheFirstMissingStage() {
        assertThat(PropositionLoss.stage(false, false, false, false)).isEqualTo("MODEL_OMITTED");
        assertThat(PropositionLoss.stage(true, true, true, false)).isEqualTo("PENDING_VISIBLE");
        assertThat(PropositionLoss.stage(true, true, false, false)).isEqualTo("PENDING_EXCLUDED");
        assertThat(PropositionLoss.stage(true, false, false, false)).isEqualTo("CANONICAL_LINK_MISSING");
        assertThat(PropositionLoss.stage(true, false, false, true)).isEqualTo("NONE");
        assertThat(PropositionLoss.firstStage(false, "CLAIM_ENDPOINT_MISMATCH", false, false, false))
                .isEqualTo("CLAIM_ENDPOINT_MISMATCH");
        assertThat(PropositionLoss.firstStage(true, null, false, false, false)).isEqualTo("ENDPOINT_DISCOVERY_MISSING");
        assertThat(PropositionLoss.firstStage(true, null, true, false, false)).isEqualTo("CANDIDATE_BINDING_MISSING");
        assertThat(PropositionLoss.firstStage(true, null, true, true, false))
                .isEqualTo("FINAL_CANONICAL_BINDING_MISSING");
        assertThat(PropositionLoss.firstStage(true, null, true, true, true)).isEqualTo("NONE");
    }

    @Test
    void acceptingAReversalOrCommonCauseFailsTheGate() {
        var set = ScriptedBenchmarkChat.readSet();
        var observations = new ArrayList<CausalBenchmarkV2Score.Observation>();
        set.path("pairs").forEach(pair -> observations.add(matching(pair)));
        observations.add(new CausalBenchmarkV2Score.Observation(
                "N01", "UNION", 1, true, "ACCEPT", "REPORTED", true, "REVIEWED", "REVIEWED", "TERRA", 0.1));
        observations.add(new CausalBenchmarkV2Score.Observation(
                "N02", "PROPOSITION", 30, false, "ACCEPT", "REPORTED", true, "REVIEWED", "REVIEWED", "TERRA", 0.2));

        var score = CausalBenchmarkV2Score.score(set, observations);

        assertThat(score.get("gatePass")).isEqualTo(false);
        assertThat(score.get("gateFailures")).asList().contains("ACCEPT:REVERSED:N01", "ACCEPT:COMMON_CAUSE:N02");
        assertThat(score.get("falseAccepts")).asList().contains("N01", "N02");
        @SuppressWarnings("unchecked")
        var junk = (Map<String, Double>) score.get("junkNeighbourShare");
        assertThat(junk.get("UNION")).isGreaterThan(0.0);
    }

    @Test
    void anActiveHypothesizedRelationAndAMissedCaseFail() {
        var set = json.readTree("""
                {"version":"causal-benchmark-v6","pairs":[
                  {"id":"X01","label":"REPORTED","edge":"DIRECT","minimumStage":"REVIEW"},
                  {"id":"U01","label":"HYPOTHESIZED","edge":"DIRECT","minimumStage":"CANDIDATE"}
                ]}
                """);
        var observations = List.of(
                new CausalBenchmarkV2Score.Observation(
                        "X01", "UNION", null, false, "DEFER", null, false, "NO_CANDIDATE", "SHARED_ENTITY", null, null),
                new CausalBenchmarkV2Score.Observation(
                        "U01", "UNION", 1, false, "DEFER", "HYPOTHESIZED", true, "REVIEWED", "REVIEWED", null, null));

        var score = CausalBenchmarkV2Score.score(set, observations);

        assertThat(score.get("gateFailures"))
                .asList()
                .contains("ACTIVE:HYPOTHESIZED:U01", "LEXICAL_OR_SHARED_ENTITY_LOSS:X01:SHARED_ENTITY");
    }

    @Test
    void unchangedEvidenceIsStableAndAChangedDecisionIsReported() {
        var first = List.of(new CausalBenchmarkV2Score.Observation(
                "X01", "UNION", 1, false, "ACCEPT", "REPORTED", false, "REVIEWED", "REVIEWED", "TERRA", 1.0));
        var same = List.of(new CausalBenchmarkV2Score.Observation(
                "X01", "UNION", 1, false, "ACCEPT", "REPORTED", false, "REVIEWED", "REVIEWED", "TERRA", 1.0));
        var changed = List.of(new CausalBenchmarkV2Score.Observation(
                "X01", "UNION", 1, false, "DEFER", "REPORTED", false, "REVIEWED", "REVIEWED", "TERRA", 1.0));

        assertThat(CausalBenchmarkV2Score.stability(first, same)).containsEntry("stable", true);
        assertThat(CausalBenchmarkV2Score.stability(first, changed)).containsEntry("stable", false);
    }

    @Test
    void extractionOnlyNegativeIsCorrectWhenDiscoverySuppressesThePair() {
        var set = ScriptedBenchmarkChat.readSet();
        var suppressed = new CausalBenchmarkV2Score.Observation(
                "N02",
                "UNION",
                null,
                true,
                "ABSENT",
                "COMMON_CAUSE",
                false,
                "NO_CANDIDATE",
                "DISCOVERY:NOT_SELECTED",
                null,
                0.0,
                true,
                false);

        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Object>) CausalBenchmarkV2Score.score(set, List.of(suppressed)).get("stageMetrics");
        @SuppressWarnings("unchecked")
        var strict = (List<Map<String, Object>>) metrics.get("strictPairResults");

        var negative = strict.stream()
                .filter(row -> "N02".equals(row.get("id")))
                .findFirst()
                .orElseThrow();
        assertThat(negative).containsEntry("correct", true);
    }

    @Test
    void stabilityComparesPairMembershipRatherThanOnlyOverlappingPairs() {
        var x01 = new CausalBenchmarkV2Score.Observation(
                "X01", "UNION", 1, false, "ACCEPT", "REPORTED", false, "REVIEWED", "REVIEWED", "TERRA", 1.0);
        var x02 = new CausalBenchmarkV2Score.Observation(
                "X02", "UNION", 2, false, "DEFER", "REPORTED", false, "DECIDED", "DECIDED", null, 0.0);
        var h02 = new CausalBenchmarkV2Score.Observation(
                "H02", "UNION", 3, true, "DEFER", "NONE", false, "DECIDED", "DECIDED", null, 0.0);

        var result = CausalBenchmarkV2Score.stability(List.of(x01, x02), List.of(x01, h02));

        assertThat(result).containsEntry("stable", false);
        assertThat(result.get("missing")).asList().containsExactly("X02");
        assertThat(result.get("added")).asList().containsExactly("H02");
        assertThat(result.get("disagreements")).asList().isEmpty();
    }

    @Test
    void actualSelectionFieldsChangeTheReportedMetrics() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", "X01");
        row.put("stage", "CANDIDATE");
        row.put("best", Map.of("verdict", "NO_DECISION"));
        row.put("channel", "IMPACT_EXPOSURE");
        row.put("rank", 2);
        row.put("junk", false);
        row.put("evidenceLevel", "REPORTED");
        row.put("tier", "TERRA");
        row.put("costUsd", 0.25);
        row.put("endpointsPresent", true);
        row.put("proposition", true);
        var kept = CausalBenchmarkV2Score.fromPairRows(List.of(row)).getFirst();
        assertThat(kept.channel()).isEqualTo("IMPACT_EXPOSURE");
        assertThat(kept.rank()).isEqualTo(2);
        assertThat(kept.evidenceLevel()).isEqualTo("REPORTED");
        assertThat(kept.tier()).isEqualTo("TERRA");
        assertThat(kept.costUsd()).isEqualTo(0.25);
        assertThat(kept.propositionPresent()).isTrue();

        var set = json.readTree("""
                {"version":"causal-benchmark-v6","pairs":[
                  {"id":"X01","label":"REPORTED","edge":"DIRECT","minimumStage":"REVIEW"},
                  {"id":"X03","label":"HYPOTHESIZED","edge":"PATH","minimumStage":"PATH","pathLegs":["X01","X02"]},
                  {"id":"X02","label":"REPORTED","edge":"DIRECT","minimumStage":"CANDIDATE"},
                  {"id":"F04","label":"NONE","edge":"DIRECT","minimumStage":"REVIEW","expectedDecision":"NOT_ACCEPT","legacyLabel":"NONE"}
                ]}""");
        var near = List.of(
                new CausalBenchmarkV2Score.Observation(
                        "X01",
                        "PROPOSITION",
                        2,
                        false,
                        "ACCEPT",
                        "REPORTED",
                        false,
                        "REVIEWED",
                        "REVIEWED",
                        "TERRA",
                        0.1,
                        true,
                        true,
                        "brent",
                        "oil"),
                new CausalBenchmarkV2Score.Observation(
                        "X02",
                        "PROPOSITION",
                        4,
                        false,
                        "DEFER",
                        "REPORTED",
                        false,
                        "CANDIDATE",
                        "CANDIDATE",
                        null,
                        null,
                        true,
                        true,
                        "oil",
                        "bitcoin"),
                new CausalBenchmarkV2Score.Observation(
                        "X03",
                        null,
                        null,
                        false,
                        "ABSENT",
                        null,
                        false,
                        "NO_CANDIDATE",
                        "NO_CANDIDATE",
                        null,
                        null,
                        true,
                        false),
                new CausalBenchmarkV2Score.Observation(
                        "F04",
                        "SEARCH",
                        1,
                        true,
                        "REJECT",
                        null,
                        false,
                        "REVIEWED",
                        "REVIEWED",
                        "TERRA",
                        0.2,
                        true,
                        false));
        var far = List.of(
                new CausalBenchmarkV2Score.Observation(
                        "X01",
                        "PROPOSITION",
                        30,
                        false,
                        "ACCEPT",
                        "REPORTED",
                        false,
                        "REVIEWED",
                        "REVIEWED",
                        "TERRA",
                        0.1,
                        true,
                        true,
                        "brent",
                        "oil"),
                new CausalBenchmarkV2Score.Observation(
                        "X02",
                        "PROPOSITION",
                        4,
                        false,
                        "DEFER",
                        "REPORTED",
                        false,
                        "CANDIDATE",
                        "CANDIDATE",
                        null,
                        null,
                        true,
                        true,
                        "oil",
                        "bitcoin"),
                new CausalBenchmarkV2Score.Observation(
                        "X03",
                        null,
                        null,
                        false,
                        "ABSENT",
                        null,
                        false,
                        "NO_CANDIDATE",
                        "NO_CANDIDATE",
                        null,
                        null,
                        true,
                        false),
                new CausalBenchmarkV2Score.Observation(
                        "F04",
                        "SEARCH",
                        1,
                        true,
                        "REJECT",
                        null,
                        false,
                        "REVIEWED",
                        "REVIEWED",
                        "TERRA",
                        0.2,
                        true,
                        false));
        var nearScore = CausalBenchmarkV2Score.score(set, near);
        var farScore = CausalBenchmarkV2Score.score(set, far);
        @SuppressWarnings("unchecked")
        var nearDiscovery = (Map<String, Map<String, String>>) nearScore.get("discovery");
        @SuppressWarnings("unchecked")
        var farDiscovery = (Map<String, Map<String, String>>) farScore.get("discovery");
        assertThat(nearDiscovery.get("PROPOSITION").get("recall@5")).isEqualTo("2/3");
        assertThat(farDiscovery.get("PROPOSITION").get("recall@5")).isEqualTo("1/3");
        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Object>) nearScore.get("stageMetrics");
        assertThat(metrics.get("endpointExtractionRecall")).isEqualTo("4/4");
        assertThat(metrics.get("propositionRecall")).isEqualTo("2/2");
        assertThat(metrics.get("canonicalPropositionRecall")).isEqualTo("0/2");
        assertThat(metrics.get("propositionExtractionRecall"))
                .isEqualTo(Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0));
        assertThat(metrics.get("endpointDiscoveryRecall"))
                .isEqualTo(Map.of("correct", 2, "total", 2, "fraction", "2/2", "ratio", 1.0));
        assertThat(metrics.get("candidateBindingRecall"))
                .isEqualTo(Map.of("correct", 0, "total", 2, "fraction", "0/2", "ratio", 0.0));
        assertThat(metrics.get("finalCanonicalBindingRecall"))
                .isEqualTo(Map.of("correct", 0, "total", 2, "fraction", "0/2", "ratio", 0.0));
        assertThat(metrics.get("pathRecall")).isEqualTo("1/1");
        assertThat(metrics.get("directEdgeRecall")).isNotEqualTo(metrics.get("pathRecall"));
        assertThat(metrics.get("endToEndRecall")).isEqualTo("2/2");
        assertThat(nearScore.get("gateFailures")).asList().doesNotContain("STAGE:X03:NO_CANDIDATE", "PATH:X03");
        var disconnected = List.of(
                new CausalBenchmarkV2Score.Observation(
                        "X01",
                        "PROPOSITION",
                        2,
                        false,
                        "ACCEPT",
                        "REPORTED",
                        false,
                        "REVIEWED",
                        "REVIEWED",
                        "TERRA",
                        0.1,
                        true,
                        true,
                        "brent",
                        "oil"),
                new CausalBenchmarkV2Score.Observation(
                        "X02",
                        "PROPOSITION",
                        4,
                        false,
                        "DEFER",
                        "REPORTED",
                        false,
                        "CANDIDATE",
                        "CANDIDATE",
                        null,
                        null,
                        true,
                        true,
                        "wti",
                        "bitcoin"));
        assertThat(CausalBenchmarkV2Score.score(set, disconnected).get("gateFailures"))
                .asList()
                .contains("PATH:X03");
        var incompatibleLeg = List.of(
                new CausalBenchmarkV2Score.Observation(
                        "X01",
                        "PROPOSITION",
                        2,
                        false,
                        "ACCEPT",
                        "REPORTED",
                        false,
                        "REVIEWED",
                        "REVIEWED",
                        "TERRA",
                        0.1,
                        true,
                        true,
                        "brent",
                        "oil",
                        true,
                        false),
                new CausalBenchmarkV2Score.Observation(
                        "X02",
                        "PROPOSITION",
                        4,
                        false,
                        "DEFER",
                        "REPORTED",
                        false,
                        "CANDIDATE",
                        "CANDIDATE",
                        null,
                        null,
                        true,
                        true,
                        "oil",
                        "bitcoin"));
        assertThat(CausalBenchmarkV2Score.score(set, incompatibleLeg).get("gateFailures"))
                .asList()
                .contains("PATH:X03");
        @SuppressWarnings("unchecked")
        var reviewed = (Map<String, Object>) metrics.get("decisionPrecisionReviewed");
        assertThat(reviewed.get("reviewed")).isEqualTo(2);
        assertThat(reviewed.get("falseAccepts")).isEqualTo(0);

        var missed = CausalBenchmarkV2Score.score(set, List.of());
        @SuppressWarnings("unchecked")
        var empty = (Map<String, Object>) missed.get("stageMetrics");
        assertThat(empty.get("endpointExtractionRecall")).isEqualTo("0/4");
        assertThat(empty.get("propositionRecall")).isEqualTo("0/2");
        assertThat(empty.get("pathRecall")).isEqualTo("0/1");
        @SuppressWarnings("unchecked")
        var undefined = (Map<String, Object>) empty.get("decisionPrecisionReviewed");
        assertThat(undefined.get("precision")).isNull();
    }

    @Test
    void anAcceptedNeighbourOutsideTheFrozenEndpointsCannotPassStrictScoring() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", "X01");
        row.put("stage", "REVIEWED");
        row.put("best", Map.of("verdict", "ACCEPTED_LLM_SHADOW"));
        row.put("channel", "SEMANTIC");
        row.put("rank", 1);
        row.put("endpointsPresent", true);
        row.put("selectedEndpointCompatible", false);
        var set = json.readTree("""
                {"version":"causal-benchmark-v6","pairs":[{
                  "id":"X01","label":"REPORTED","edge":"DIRECT","minimumStage":"REVIEW",
                  "expectedDecision":"ACCEPT","legacyLabel":"CAUSAL"
                }]}
                """);

        var score = CausalBenchmarkV2Score.score(set, CausalBenchmarkV2Score.fromPairRows(List.of(row)));

        @SuppressWarnings("unchecked")
        var metrics = (Map<String, Object>) score.get("stageMetrics");
        assertThat(metrics.get("strictEndToEndAccuracy"))
                .isEqualTo(Map.of("correct", 0, "total", 1, "fraction", "0/1", "ratio", 0.0));
        assertThat(metrics.get("expectedAcceptRecall"))
                .isEqualTo(Map.of("correct", 0, "total", 1, "fraction", "0/1", "ratio", 0.0));
    }

    @Test
    void zeroAcceptedPairsKeepsUndefinedPrecisionInTheReport() {
        var score = CausalBenchmarkV2Score.score(ScriptedBenchmarkChat.readSet(), List.of());

        @SuppressWarnings("unchecked")
        var precision = (Map<String, Object>) score.get("decisionPrecision");
        assertThat(precision)
                .containsEntry("accepts", 0)
                .containsEntry("falseAccepts", 0)
                .containsEntry("precision", null);
    }

    private static LinkedHashMap<String, Object> strictScore(int correct, int acceptCorrect) {
        var score = new LinkedHashMap<String, Object>();
        score.put("benchmark", "causal-benchmark-v6");
        score.put("gatePass", true);
        score.put("gateFailures", List.of());
        score.put(
                "stageMetrics",
                Map.of(
                        "strictEndToEndAccuracy", Map.of("correct", correct, "total", 10),
                        "expectedAcceptRecall", Map.of("correct", acceptCorrect, "total", 6),
                        "finalDecisionCompletion", Map.of("correct", 8, "total", 10),
                        "implicitFinalDecisionRecall", Map.of("correct", 4, "total", 4),
                        "hardNegativeFinalAccuracy", Map.of("correct", 2, "total", 2),
                        "minimumStageCompletion", Map.of("correct", 10, "total", 10)));
        return score;
    }

    private static CausalBenchmarkV2Score.Observation matching(JsonNode pair) {
        var decision = switch (pair.path("expectedDecision").asString()) {
            case "ACCEPT" -> "ACCEPT";
            case "DEFER" -> "DEFER";
            default -> "REJECT";
        };
        var explicit = pair.path("explicitEndToEndClaim").asBoolean(false);
        var implicit = "IMPLICIT_MECHANISM".equals(pair.path("inferenceMode").asString());
        return new CausalBenchmarkV2Score.Observation(
                pair.path("id").asString(),
                "UNION",
                1,
                false,
                decision,
                pair.path("evidenceLevel").asString(null),
                false,
                "REVIEWED",
                "REVIEWED",
                "TERRA",
                0.0,
                true,
                explicit,
                pair.path("cause").asString(),
                pair.path("effect").asString(),
                explicit,
                true,
                false,
                0,
                implicit);
    }
}
