package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

/**
 * Bounded best-first traversal of a directed graph using only JDK collections.
 *
 * <p>The search returns simple paths only: a node cannot occur twice in one path. Edge rank must be
 * positive, so the priority queue can return lower-ranked paths before more expensive alternatives.
 * Finding a path is retrieval only and does not imply a causal verdict.</p>
 */
public final class BoundedDirectedPathSearch {
    private BoundedDirectedPathSearch() {}

    public static <N, R> Result<N, R> find(
            N source,
            N target,
            Collection<Edge<N, R>> edges,
            int minimumHops,
            int maximumHops,
            int maximumPaths,
            int maximumStates) {
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(target, "target must not be null");
        Objects.requireNonNull(edges, "edges must not be null");
        if (source.equals(target)) throw new IllegalArgumentException("source equals target");
        if (minimumHops <= 0 || maximumHops < minimumHops) {
            throw new IllegalArgumentException("invalid hop bounds");
        }
        if (maximumPaths <= 0 || maximumStates <= 0) {
            throw new IllegalArgumentException("search limits must be positive");
        }

        var adjacency = adjacency(edges);
        var queue = new PriorityQueue<State<N, R>>(stateComparator());
        queue.add(State.start(source));
        var paths = new ArrayList<Path<N, R>>(Math.min(maximumPaths, 32));
        var inspectedStates = 0;
        var truncated = false;

        while (!queue.isEmpty()) {
            if (inspectedStates >= maximumStates) {
                truncated = true;
                break;
            }
            var state = queue.remove();
            inspectedStates++;
            var hops = state.edges().size();
            if (state.node().equals(target)) {
                if (hops >= minimumHops) {
                    paths.add(new Path<>(state.edges(), state.rank()));
                    if (paths.size() >= maximumPaths) {
                        truncated = !queue.isEmpty();
                        break;
                    }
                }
                continue;
            }
            if (hops >= maximumHops) continue;

            for (var edge : adjacency.getOrDefault(state.node(), List.of())) {
                if (state.visited().contains(edge.target())) continue;
                queue.add(state.append(edge));
            }
        }
        return new Result<>(paths, inspectedStates, truncated);
    }

    private static <N, R> Map<N, List<Edge<N, R>>> adjacency(Collection<Edge<N, R>> edges) {
        var mutable = new HashMap<N, List<Edge<N, R>>>();
        for (var edge : edges)
            mutable.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(edge);
        var edgeOrder = Comparator.<Edge<N, R>>comparingInt(Edge::rank)
                .thenComparing(edge -> edge.target().toString())
                .thenComparing(edge -> edge.reference().toString());
        var result = new HashMap<N, List<Edge<N, R>>>();
        mutable.forEach((node, outgoing) ->
                result.put(node, outgoing.stream().sorted(edgeOrder).toList()));
        return result;
    }

    private static <N, R> Comparator<State<N, R>> stateComparator() {
        return Comparator.<State<N, R>>comparingInt(State::rank)
                .thenComparingInt(state -> state.edges().size())
                .thenComparing(State::stableKey);
    }

    public record Edge<N, R>(N source, N target, R reference, int rank) {
        public Edge {
            Objects.requireNonNull(source, "edge source must not be null");
            Objects.requireNonNull(target, "edge target must not be null");
            Objects.requireNonNull(reference, "edge reference must not be null");
            if (source.equals(target)) throw new IllegalArgumentException("self edge is not supported");
            if (rank <= 0) throw new IllegalArgumentException("edge rank must be positive");
        }
    }

    public record Path<N, R>(List<Edge<N, R>> edges, int rank) {
        public Path {
            edges = List.copyOf(Objects.requireNonNull(edges, "path edges must not be null"));
            if (edges.isEmpty() || rank <= 0) throw new IllegalArgumentException("path must not be empty");
            var visited = new LinkedHashSet<N>();
            visited.add(edges.getFirst().source());
            var expected = edges.getFirst().source();
            var actualRank = 0;
            for (var edge : edges) {
                if (!edge.source().equals(expected) || !visited.add(edge.target())) {
                    throw new IllegalArgumentException("path is broken or cyclic");
                }
                expected = edge.target();
                actualRank += edge.rank();
            }
            if (rank != actualRank) throw new IllegalArgumentException("path rank does not match edges");
        }
    }

    public record Result<N, R>(List<Path<N, R>> paths, int inspectedStates, boolean truncated) {
        public Result {
            paths = List.copyOf(Objects.requireNonNull(paths, "paths must not be null"));
            if (inspectedStates < 0) throw new IllegalArgumentException("inspectedStates must not be negative");
        }
    }

    private record State<N, R>(N node, List<Edge<N, R>> edges, LinkedHashSet<N> visited, int rank, String stableKey) {
        private static <N, R> State<N, R> start(N source) {
            var visited = new LinkedHashSet<N>();
            visited.add(source);
            return new State<>(source, List.of(), visited, 0, source.toString());
        }

        private State<N, R> append(Edge<N, R> edge) {
            var nextEdges = new ArrayList<>(edges);
            nextEdges.add(edge);
            var nextVisited = new LinkedHashSet<>(visited);
            nextVisited.add(edge.target());
            return new State<>(
                    edge.target(),
                    List.copyOf(nextEdges),
                    nextVisited,
                    rank + edge.rank(),
                    stableKey + "/" + edge.target() + ":" + edge.reference());
        }
    }
}
