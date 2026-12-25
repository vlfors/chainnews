package dev.vlfors.chainnews.candidates.internal.application.ranking;

import java.util.Map;
import java.util.TreeMap;

/**
 * REL-45: how one target's candidate pool was narrowed, stage by stage, and where an empty pool became empty.
 *
 * <p>Count keys: {@code anchors.confirmed}, {@code anchors.provisional} (anchors searched);
 * {@code sql.<REASON>} — anchor-source pairs by the first SQL prefilter they fail, or {@code sql.PASSED}
 * (a source shared through two anchors counts twice); {@code sql.perAnchorLimitDropped}; {@code pool.union}
 * (distinct sources = {@code pool_size_before}); {@code policy.ineligible}, {@code policy.eligible};
 * {@code pool.afterTruncation} (= {@code pool_size_after}); and, added by the generator,
 * {@code selected.search}, {@code selected.claim}.</p>
 *
 * <p>{@code emptiedAt}: {@code TARGET_MISSING_TIME}, {@code NO_ANCHORS}, {@code NO_SHARED_SOURCES},
 * {@code SQL_PREFILTER}, {@code POLICY}, or {@code null} when eligible sources remain.</p>
 */
public record PoolFunnel(Map<String, Long> counts, String emptiedAt) {
    public static final PoolFunnel NONE = new PoolFunnel(Map.of(), null);

    public PoolFunnel {
        counts = Map.copyOf(counts);
    }

    public PoolFunnel with(String key, long value) {
        var copy = new TreeMap<>(counts);
        copy.put(key, value);
        return new PoolFunnel(copy, emptiedAt);
    }

    /** Stored as one JSON object: the counts plus {@code emptiedAt} when set. */
    public Map<String, Object> asMap() {
        var result = new TreeMap<String, Object>(counts);
        if (emptiedAt != null) result.put("emptiedAt", emptiedAt);
        return result;
    }
}
