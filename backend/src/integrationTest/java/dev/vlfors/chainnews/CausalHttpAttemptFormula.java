package dev.vlfors.chainnews;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.LinkedHashMap;
import java.util.Map;

/** Exact for scripted/single-route runs; explicit upper bound when a provider failover route count is greater than one. */
final class CausalHttpAttemptFormula {
    private CausalHttpAttemptFormula() {}

    static Map<String, Object> read(JdbcClient db, int analysisRoutes, int terraRoutes, int solRoutes) {
        var analysis = db.sql("""
                SELECT count(*) AS base, count(*) FILTER (WHERE repaired) AS repair
                FROM causal_analysis_attempts
                """)
                .query((row, n) -> new long[] {row.getLong("base"), row.getLong("repair")})
                .single();
        var review = db.sql("""
                SELECT coalesce(sum(attempt_count) FILTER (WHERE model_tier = 'TERRA'), 0) AS terra,
                       coalesce(sum(attempt_count) FILTER (WHERE model_tier = 'SOL'), 0) AS sol
                FROM causal_model_review_calls
                """)
                .query((row, n) -> new long[] {row.getLong("terra"), row.getLong("sol")})
                .single();
        return calculate(
                new Components(analysis[0], analysis[1], review[0], review[1]), analysisRoutes, terraRoutes, solRoutes);
    }

    static Map<String, Object> calculate(Components components, int analysisRoutes, int terraRoutes, int solRoutes) {
        if (analysisRoutes <= 0 || terraRoutes <= 0 || solRoutes <= 0) {
            throw new IllegalArgumentException("route counts must be positive");
        }
        var analysisHttp = (components.analysisBase() + components.analysisRepair()) * analysisRoutes;
        var terraHttp = components.terraAttempts() * terraRoutes;
        var solHttp = components.solAttempts() * solRoutes;
        var result = new LinkedHashMap<String, Object>();
        result.put(
                "formula",
                "(analysisBase + analysisRepair) * analysisRoutes"
                        + " + terraAttempts * terraRoutes + solAttempts * solRoutes");
        result.put("analysisBase", components.analysisBase());
        result.put("analysisRepair", components.analysisRepair());
        result.put("terraAttempts", components.terraAttempts());
        result.put("solAttempts", components.solAttempts());
        result.put("analysisRoutes", analysisRoutes);
        result.put("terraRoutes", terraRoutes);
        result.put("solRoutes", solRoutes);
        result.put("httpAttemptBound", analysisHttp + terraHttp + solHttp);
        result.put("exact", analysisRoutes == 1 && terraRoutes == 1 && solRoutes == 1);
        return Map.copyOf(result);
    }

    record Components(long analysisBase, long analysisRepair, long terraAttempts, long solAttempts) {
        Components {
            if (analysisBase < 0
                    || analysisRepair < 0
                    || terraAttempts < 0
                    || solAttempts < 0
                    || analysisRepair > analysisBase) {
                throw new IllegalArgumentException("invalid attempt components");
            }
        }
    }
}
