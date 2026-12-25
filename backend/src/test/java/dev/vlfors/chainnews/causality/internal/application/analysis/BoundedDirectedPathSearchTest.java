package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BoundedDirectedPathSearchTest {
    @Test
    void findsAGroundedMediatedPathWithoutTreatingTheDirectEdgeAsAMechanism() {
        var edges = List.of(
                edge("A", "D", "direct", 1), edge("A", "B", "ab", 1), edge("B", "C", "bc", 1), edge("C", "D", "cd", 1));

        var result = search("A", "D", edges, 2, 4);

        assertThat(result.paths()).singleElement().satisfies(path -> {
            assertThat(path.edges())
                    .extracting(BoundedDirectedPathSearch.Edge::reference)
                    .containsExactly("ab", "bc", "cd");
            assertThat(path.rank()).isEqualTo(3);
        });
    }

    @Test
    void followsDirectionAndCannotTurnACycleOrCommonCauseIntoAPath() {
        var edges = List.of(
                edge("A", "B", "ab", 1),
                edge("B", "A", "ba", 1),
                edge("X", "A", "xa", 1),
                edge("X", "D", "xd", 1),
                edge("B", "C", "bc", 1));

        assertThat(search("A", "D", edges, 2, 4).paths()).isEmpty();
    }

    @Test
    void returnsLowerRankedPathsFirstAndKeepsAlternatives() {
        var edges = List.of(
                edge("A", "B", "ab", 2), edge("B", "D", "bd", 2), edge("A", "C", "ac", 1), edge("C", "D", "cd", 1));

        var result = search("A", "D", edges, 2, 4);

        assertThat(result.paths()).hasSize(2);
        assertThat(result.paths().getFirst().edges())
                .extracting(BoundedDirectedPathSearch.Edge::reference)
                .containsExactly("ac", "cd");
        assertThat(result.paths())
                .extracting(BoundedDirectedPathSearch.Path::rank)
                .containsExactly(2, 4);
    }

    @Test
    void doesNotCrossTheConfiguredHopBoundary() {
        var edges = List.of(
                edge("A", "B", "ab", 1),
                edge("B", "C", "bc", 1),
                edge("C", "D", "cd", 1),
                edge("D", "E", "de", 1),
                edge("E", "F", "ef", 1));

        assertThat(search("A", "F", edges, 2, 4).paths()).isEmpty();
        assertThat(search("A", "E", edges, 2, 4).paths()).singleElement();
    }

    @Test
    void reportsInsteadOfHidingAnOperationalSearchLimit() {
        var result = BoundedDirectedPathSearch.find(
                "A",
                "D",
                List.of(edge("A", "B", "ab", 1), edge("B", "C", "bc", 1), edge("C", "D", "cd", 1)),
                2,
                4,
                32,
                1);

        assertThat(result.paths()).isEmpty();
        assertThat(result.truncated()).isTrue();
    }

    private static BoundedDirectedPathSearch.Result<String, String> search(
            String source,
            String target,
            List<BoundedDirectedPathSearch.Edge<String, String>> edges,
            int minimumHops,
            int maximumHops) {
        return BoundedDirectedPathSearch.find(source, target, edges, minimumHops, maximumHops, 32, 10_000);
    }

    private static BoundedDirectedPathSearch.Edge<String, String> edge(
            String source, String target, String reference, int rank) {
        return new BoundedDirectedPathSearch.Edge<>(source, target, reference, rank);
    }
}
