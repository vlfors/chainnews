package dev.vlfors.chainnews;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** One run-level decision point: local stage failures are reported but never promoted to a global stop. */
final class CausalBenchmarkRunGovernor {
    private static final Set<String> GLOBAL_STAGE_REASONS = Set.of(
            "CALL_LIMIT",
            "USD_LIMIT",
            "FINAL_PATH_USD_LIMIT",
            "FINAL_PATH_PROVIDER_USAGE_UNAVAILABLE",
            "FINAL_PATH_PACING_INTERRUPTED",
            "FINAL_PATH_JOURNAL_WRITE_FAILED",
            "FINAL_PATH_CHECKPOINT_READ_FAILED");

    private CausalBenchmarkRunGovernor() {}

    static Decision decide(String stageReason, String dispatchStopReason, double spentUsd, double maximumUsd) {
        if (Double.isNaN(spentUsd) || spentUsd < 0 || !Double.isFinite(maximumUsd) || maximumUsd <= 0) {
            throw new IllegalArgumentException("non-negative spend and a finite positive maximum are required");
        }
        if (dispatchStopReason != null && !dispatchStopReason.isBlank()) {
            return Decision.stop(dispatchStopReason);
        }
        if (isGlobal(stageReason)) return Decision.stop(normalize(stageReason));
        if (spentUsd >= maximumUsd) return Decision.stop("USD_LIMIT");
        return Decision.proceed(stageReason);
    }

    static boolean isGlobal(String reason) {
        return reason != null && GLOBAL_STAGE_REASONS.contains(reason);
    }

    private static String normalize(String reason) {
        return "FINAL_PATH_USD_LIMIT".equals(reason) ? "USD_LIMIT" : reason;
    }

    record Decision(boolean stopRun, String terminalReason, String localReason) {
        static Decision stop(String terminalReason) {
            return new Decision(true, terminalReason, null);
        }

        static Decision proceed(String localReason) {
            return new Decision(false, null, localReason);
        }

        Map<String, Object> report() {
            var report = new LinkedHashMap<String, Object>();
            report.put("action", stopRun ? "STOP_RUN" : "CONTINUE_RUN");
            report.put("terminalReason", terminalReason);
            report.put("localReason", localReason);
            return Collections.unmodifiableMap(report);
        }
    }
}
