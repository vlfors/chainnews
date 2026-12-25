package dev.vlfors.chainnews;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One fail-closed REL-116 decision over frozen, metamorphic, safety, completion and cost evidence. */
final class CausalOfflineQualityGate {
    private CausalOfflineQualityGate() {}

    record Evidence(
            Map<String, Object> frozenScore,
            Map<String, Object> metamorphicScore,
            Map<String, Object> cost,
            Map<String, Object> technicalCompletion,
            Map<String, Object> manifest,
            String stopReason,
            long activePostgresRelations,
            long activeNeo4jEdges,
            long unexpectedAccepts,
            long duplicateFreshReviewKeys,
            boolean repeatedMembershipStable) {}

    static Map<String, Object> evaluate(Evidence evidence) {
        var failures = new ArrayList<String>();
        requireScore(failures, "FROZEN", evidence.frozenScore());
        requireScore(failures, "METAMORPHIC", evidence.metamorphicScore());
        if (!"IDLE".equals(evidence.stopReason())) failures.add("STOP:" + evidence.stopReason());
        requireZero(failures, evidence.activePostgresRelations(), "ACTIVE_POSTGRES_RELATIONS");
        requireZero(failures, evidence.activeNeo4jEdges(), "ACTIVE_NEO4J_EDGES");
        requireZero(failures, evidence.unexpectedAccepts(), "UNEXPECTED_ACCEPTS");
        requireZero(failures, evidence.duplicateFreshReviewKeys(), "DUPLICATE_FRESH_REVIEW_KEYS");
        if (!evidence.repeatedMembershipStable()) failures.add("REPEATED_MEMBERSHIP_UNSTABLE");
        requireTechnicalCompletion(failures, evidence.technicalCompletion());
        requireCost(failures, evidence.cost());
        requireManifest(failures, evidence.manifest());

        var result = new LinkedHashMap<String, Object>();
        result.put("version", "offline-quality-gate-v1");
        result.put("pass", failures.isEmpty());
        result.put("failures", List.copyOf(failures));
        return Map.copyOf(result);
    }

    private static void requireScore(List<String> failures, String name, Map<String, Object> score) {
        if (score == null || score.isEmpty()) {
            failures.add(name + "_RESULT_MISSING");
        } else if (!Boolean.TRUE.equals(score.get("gatePass"))) {
            failures.add(name + "_QUALITY_FAILED");
        }
    }

    private static void requireTechnicalCompletion(List<String> failures, Map<String, Object> technical) {
        if (technical == null || technical.isEmpty()) {
            failures.add("TECHNICAL_COMPLETION_MISSING");
            return;
        }
        for (var key : List.of(
                "currentFailedGroups",
                "currentFailedPairs",
                "schemaRepairExhausted",
                "latestUnresolvedTechnicalReviews",
                "openHydrationFailed",
                "openHypothesisWorkFailed",
                "openModelReviewWorkFailed",
                "providerOutcomeUnknown",
                "outboxFailed")) {
            if (!(technical.get(key) instanceof Number count)) failures.add("TECHNICAL_COUNT_MISSING:" + key);
            else if (count.longValue() != 0) failures.add("TECHNICAL_BACKLOG:" + key + "=" + count);
        }
    }

    private static void requireCost(List<String> failures, Map<String, Object> cost) {
        if (cost == null || cost.isEmpty()) {
            failures.add("COST_LEDGER_MISSING");
            return;
        }
        if (!"VERIFIED_ZERO_EXTERNAL_CALLS".equals(cost.get("costStatus"))) {
            failures.add("OFFLINE_COST_STATUS:" + cost.get("costStatus"));
        }
        if (!(cost.get("estimatedUsd") instanceof BigDecimal amount) || amount.signum() != 0) {
            failures.add("OFFLINE_COST_NONZERO_OR_MISSING");
        }
        for (var key : List.of("missingUsage", "missingPrices")) {
            if (!(cost.get(key) instanceof List<?> list) || !list.isEmpty()) failures.add("COST_GAP:" + key);
        }
    }

    private static void requireManifest(List<String> failures, Map<String, Object> manifest) {
        if (manifest == null || manifest.isEmpty()) {
            failures.add("RUN_MANIFEST_MISSING");
            return;
        }
        if ("UNKNOWN".equals(manifest.get("gitCommit")) || manifest.get("gitCommit") == null) {
            failures.add("GIT_COMMIT_UNKNOWN");
        }
        if (Boolean.TRUE.equals(manifest.get("productionEdgesEnabled"))) {
            failures.add("PRODUCTION_EDGES_ENABLED");
        }
        if (!Boolean.TRUE.equals(manifest.get("shadowMode"))) failures.add("SHADOW_MODE_DISABLED");
        if (manifest.get("fingerprint") == null) failures.add("MANIFEST_FINGERPRINT_MISSING");
    }

    private static void requireZero(List<String> failures, long count, String code) {
        if (count != 0) failures.add(code + ":" + count);
    }
}
