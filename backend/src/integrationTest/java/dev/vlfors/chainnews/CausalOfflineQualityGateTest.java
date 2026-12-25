package dev.vlfors.chainnews;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CausalOfflineQualityGateTest {
    @Test
    void passesOnlyWithBothQualityRunsReconciledZeroCostAndSafetyEvidence() {
        var result = CausalOfflineQualityGate.evaluate(new Fixture().evidence());

        assertThat(result).containsEntry("pass", true);
        assertThat(result.get("failures")).asList().isEmpty();
    }

    @Test
    void missingFrozenResultFailsClosed() {
        var fixture = new Fixture();
        fixture.frozenScore = Map.of();

        assertOnlyFailure(fixture, "FROZEN_RESULT_MISSING");
    }

    @Test
    void failedFrozenScoreFailsClosed() {
        var fixture = new Fixture();
        fixture.frozenScore = Map.of("gatePass", false);

        assertOnlyFailure(fixture, "FROZEN_QUALITY_FAILED");
    }

    @Test
    void missingMetamorphicResultFailsClosed() {
        var fixture = new Fixture();
        fixture.metamorphicScore = Map.of();

        assertOnlyFailure(fixture, "METAMORPHIC_RESULT_MISSING");
    }

    @Test
    void failedMetamorphicScoreFailsClosed() {
        var fixture = new Fixture();
        fixture.metamorphicScore = Map.of("gatePass", false);

        assertOnlyFailure(fixture, "METAMORPHIC_QUALITY_FAILED");
    }

    @Test
    void nonIdleRunFailsClosed() {
        var fixture = new Fixture();
        fixture.stopReason = "TIMEOUT";

        assertOnlyFailure(fixture, "STOP:TIMEOUT");
    }

    @Test
    void activePostgresRelationsFailClosed() {
        var fixture = new Fixture();
        fixture.activePostgresRelations = 1;

        assertOnlyFailure(fixture, "ACTIVE_POSTGRES_RELATIONS:1");
    }

    @Test
    void activeNeo4jEdgesFailClosed() {
        var fixture = new Fixture();
        fixture.activeNeo4jEdges = 2;

        assertOnlyFailure(fixture, "ACTIVE_NEO4J_EDGES:2");
    }

    @Test
    void unexpectedAcceptsFailClosed() {
        var fixture = new Fixture();
        fixture.unexpectedAccepts = 3;

        assertOnlyFailure(fixture, "UNEXPECTED_ACCEPTS:3");
    }

    @Test
    void duplicateFreshReviewKeysFailClosed() {
        var fixture = new Fixture();
        fixture.duplicateFreshReviewKeys = 1;

        assertOnlyFailure(fixture, "DUPLICATE_FRESH_REVIEW_KEYS:1");
    }

    @Test
    void unstableRepeatedMembershipFailsClosed() {
        var fixture = new Fixture();
        fixture.repeatedMembershipStable = false;

        assertOnlyFailure(fixture, "REPEATED_MEMBERSHIP_UNSTABLE");
    }

    @Test
    void missingTechnicalCompletionFailsClosed() {
        var fixture = new Fixture();
        fixture.technicalCompletion = Map.of();

        assertOnlyFailure(fixture, "TECHNICAL_COMPLETION_MISSING");
    }

    @Test
    void missingTechnicalCountFailsClosed() {
        var fixture = new Fixture();
        var technical = new LinkedHashMap<>(technical());
        technical.remove("latestUnresolvedTechnicalReviews");
        fixture.technicalCompletion = Map.copyOf(technical);

        assertOnlyFailure(fixture, "TECHNICAL_COUNT_MISSING:latestUnresolvedTechnicalReviews");
    }

    @Test
    void technicalBacklogFailsClosed() {
        var fixture = new Fixture();
        var technical = new LinkedHashMap<>(technical());
        technical.put("currentFailedPairs", 2L);
        fixture.technicalCompletion = Map.copyOf(technical);

        assertOnlyFailure(fixture, "TECHNICAL_BACKLOG:currentFailedPairs=2");
    }

    @Test
    void missingCostLedgerFailsClosed() {
        var fixture = new Fixture();
        fixture.cost = Map.of();

        assertOnlyFailure(fixture, "COST_LEDGER_MISSING");
    }

    @Test
    void unverifiedCostStatusFailsClosed() {
        var fixture = new Fixture();
        fixture.cost = cost("COST_UNVERIFIED", BigDecimal.ZERO, List.of(), List.of());

        assertOnlyFailure(fixture, "OFFLINE_COST_STATUS:COST_UNVERIFIED");
    }

    @Test
    void nonZeroOfflineCostFailsClosed() {
        var fixture = new Fixture();
        fixture.cost = cost("VERIFIED_ZERO_EXTERNAL_CALLS", new BigDecimal("0.000001"), List.of(), List.of());

        assertOnlyFailure(fixture, "OFFLINE_COST_NONZERO_OR_MISSING");
    }

    @Test
    void missingUsageFailsClosed() {
        var fixture = new Fixture();
        fixture.cost = cost("VERIFIED_ZERO_EXTERNAL_CALLS", BigDecimal.ZERO, List.of("call-1"), List.of());

        assertOnlyFailure(fixture, "COST_GAP:missingUsage");
    }

    @Test
    void missingPricesFailClosed() {
        var fixture = new Fixture();
        fixture.cost = cost("VERIFIED_ZERO_EXTERNAL_CALLS", BigDecimal.ZERO, List.of(), List.of("model-1"));

        assertOnlyFailure(fixture, "COST_GAP:missingPrices");
    }

    @Test
    void missingManifestFailsClosed() {
        var fixture = new Fixture();
        fixture.manifest = Map.of();

        assertOnlyFailure(fixture, "RUN_MANIFEST_MISSING");
    }

    @Test
    void unknownGitCommitFailsClosed() {
        var fixture = new Fixture();
        fixture.manifest = manifest("UNKNOWN", true, false, "fingerprint");

        assertOnlyFailure(fixture, "GIT_COMMIT_UNKNOWN");
    }

    @Test
    void enabledProductionEdgesFailClosed() {
        var fixture = new Fixture();
        fixture.manifest = manifest("0123456789012345678901234567890123456789", true, true, "fingerprint");

        assertOnlyFailure(fixture, "PRODUCTION_EDGES_ENABLED");
    }

    @Test
    void disabledShadowModeFailsClosed() {
        var fixture = new Fixture();
        fixture.manifest = manifest("0123456789012345678901234567890123456789", false, false, "fingerprint");

        assertOnlyFailure(fixture, "SHADOW_MODE_DISABLED");
    }

    @Test
    void missingManifestFingerprintFailsClosed() {
        var fixture = new Fixture();
        fixture.manifest = manifest("0123456789012345678901234567890123456789", true, false, null);

        assertOnlyFailure(fixture, "MANIFEST_FINGERPRINT_MISSING");
    }

    private static void assertOnlyFailure(Fixture fixture, String failure) {
        var result = CausalOfflineQualityGate.evaluate(fixture.evidence());

        assertThat(result).containsEntry("pass", false);
        assertThat(result.get("failures")).asList().containsExactly(failure);
    }

    private static Map<String, Object> cost() {
        return cost("VERIFIED_ZERO_EXTERNAL_CALLS", new BigDecimal("0.000000"), List.of(), List.of());
    }

    private static Map<String, Object> cost(
            String status, BigDecimal amount, List<String> missingUsage, List<String> missingPrices) {
        return Map.of(
                "costStatus",
                status,
                "estimatedUsd",
                amount,
                "missingUsage",
                missingUsage,
                "missingPrices",
                missingPrices);
    }

    private static Map<String, Object> technical() {
        return Map.ofEntries(
                Map.entry("currentFailedGroups", 0L),
                Map.entry("currentFailedPairs", 0L),
                Map.entry("schemaRepairExhausted", 0L),
                Map.entry("latestUnresolvedTechnicalReviews", 0L),
                Map.entry("openHydrationFailed", 0L),
                Map.entry("openHypothesisWorkFailed", 0L),
                Map.entry("openModelReviewWorkFailed", 0L),
                Map.entry("providerOutcomeUnknown", 0L),
                Map.entry("outboxFailed", 0L));
    }

    private static Map<String, Object> manifest() {
        return manifest("0123456789012345678901234567890123456789", true, false, "fingerprint");
    }

    private static Map<String, Object> manifest(
            String commit, boolean shadowMode, boolean productionEdgesEnabled, String fingerprint) {
        var values = new LinkedHashMap<String, Object>();
        values.put("gitCommit", commit);
        values.put("shadowMode", shadowMode);
        values.put("productionEdgesEnabled", productionEdgesEnabled);
        if (fingerprint != null) values.put("fingerprint", fingerprint);
        return Map.copyOf(values);
    }

    private static final class Fixture {
        private Map<String, Object> frozenScore = Map.of("gatePass", true);
        private Map<String, Object> metamorphicScore = Map.of("gatePass", true);
        private Map<String, Object> cost = cost();
        private Map<String, Object> technicalCompletion = technical();
        private Map<String, Object> manifest = manifest();
        private String stopReason = "IDLE";
        private long activePostgresRelations;
        private long activeNeo4jEdges;
        private long unexpectedAccepts;
        private long duplicateFreshReviewKeys;
        private boolean repeatedMembershipStable = true;

        private CausalOfflineQualityGate.Evidence evidence() {
            return new CausalOfflineQualityGate.Evidence(
                    frozenScore,
                    metamorphicScore,
                    cost,
                    technicalCompletion,
                    manifest,
                    stopReason,
                    activePostgresRelations,
                    activeNeo4jEdges,
                    unexpectedAccepts,
                    duplicateFreshReviewKeys,
                    repeatedMembershipStable);
        }
    }
}
