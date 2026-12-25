package dev.vlfors.chainnews.candidates.internal.domain;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Offline exhaustive comparison for a bounded corpus. Production does not persist absent pairs; this report derives
 * NOT_DISCOVERED only from the explicitly enumerated offline universe.
 */
public record CandidateCoverageReport(
        int endpointCount, int directedPairCount, Map<State, Integer> counts, Map<Pair, State> pairs) {
    public CandidateCoverageReport {
        counts = Map.copyOf(counts);
        pairs = Map.copyOf(pairs);
        if (directedPairCount != endpointCount * Math.max(0, endpointCount - 1)) {
            throw new IllegalArgumentException("directedPairCount does not match endpointCount");
        }
        if (pairs.size() != directedPairCount) throw new IllegalArgumentException("pair universe is incomplete");
    }

    public static CandidateCoverageReport compare(List<UUID> endpointIds, Map<Pair, State> production) {
        Objects.requireNonNull(endpointIds);
        Objects.requireNonNull(production);
        var endpoints = new LinkedHashSet<>(endpointIds);
        if (endpoints.size() != endpointIds.size()) throw new IllegalArgumentException("duplicate endpoint id");
        var universe = new LinkedHashMap<Pair, State>();
        for (var source : endpoints) {
            for (var target : endpoints) {
                if (source.equals(target)) continue;
                var pair = new Pair(source, target);
                universe.put(pair, production.getOrDefault(pair, State.NOT_DISCOVERED));
            }
        }
        var outside = new LinkedHashSet<>(production.keySet());
        outside.removeAll(universe.keySet());
        if (!outside.isEmpty()) throw new IllegalArgumentException("production contains pair outside corpus");
        var counts = new EnumMap<State, Integer>(State.class);
        for (var state : State.values()) counts.put(state, 0);
        universe.values().forEach(state -> counts.merge(state, 1, Integer::sum));
        return new CandidateCoverageReport(endpoints.size(), universe.size(), counts, universe);
    }

    public List<Pair> in(State state) {
        var result = new ArrayList<Pair>();
        pairs.forEach((pair, actual) -> {
            if (actual == state) result.add(pair);
        });
        return List.copyOf(result);
    }

    public record Pair(UUID sourceEndpointId, UUID targetEndpointId) {
        public Pair {
            Objects.requireNonNull(sourceEndpointId);
            Objects.requireNonNull(targetEndpointId);
            if (sourceEndpointId.equals(targetEndpointId)) throw new IllegalArgumentException("self pair");
        }
    }

    public enum State {
        NOT_DISCOVERED,
        FOUND_RANKED_OUT,
        FOUND_SELECTED,
        QUEUED,
        ASSESSED,
        TECHNICAL_BLOCKED,
        BUDGET_BLOCKED
    }
}
