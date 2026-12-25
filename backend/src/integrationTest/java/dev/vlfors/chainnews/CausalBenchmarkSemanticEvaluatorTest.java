package dev.vlfors.chainnews;

import dev.vlfors.chainnews.CausalBenchmarkSemanticEvaluator.EventPoint;
import dev.vlfors.chainnews.CausalBenchmarkSemanticEvaluator.NeighbourClass;
import dev.vlfors.chainnews.CausalBenchmarkSemanticEvaluator.PairSpec;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CausalBenchmarkSemanticEvaluatorTest {

    private static final Instant T0 = Instant.parse("2026-10-06T00:00:00Z");

    @Test
    void ranksEarlierEventsByCosineAndCountsRecallAndJunk() {
        var target =
                point("effect", "MARKET_MOVEMENT", 2, new float[] {1, 0, 0}, Set.of("Solana"), Set.of("Solana"), "A02");
        var cause =
                point("cause", "REGULATORY_DECISION", 1, new float[] {0.8f, 0.6f, 0}, Set.of("SEC"), Set.of(), "A01");
        var duplicate = point(
                "dup", "MARKET_MOVEMENT", 2, new float[] {0.99f, 0.14f, 0}, Set.of("Solana"), Set.of("Solana"), "A90");
        var later = point(
                "later", "MARKET_MOVEMENT", 5, new float[] {1, 0, 0}, Set.of("Bitcoin"), Set.of("Bitcoin"), "A91");
        var negative =
                point("neg", "LEADERSHIP_CHANGE", 1, new float[] {0.6f, 0.8f, 0}, Set.of("Tesla"), Set.of(), "A26");
        var pair = new PairSpec("P01", Set.of("effect"), Set.of("cause"), Set.of("A26"));

        var result = CausalBenchmarkSemanticEvaluator.evaluate(
                List.of(target, cause, duplicate, later, negative),
                List.of(pair),
                (source, effect) -> !source.equals("MARKET_MOVEMENT"));

        @SuppressWarnings("unchecked")
        var summary = (Map<String, Map<String, Object>>) result.get("summary");
        assertThat(summary.get("ALL")).containsEntry("recall@5", "1/1");
        @SuppressWarnings("unchecked")
        var rows = (List<Map<String, Map<String, Object>>>) result.get("pairs");
        assertThat(rows.getFirst().get("ALL")).containsEntry("causeRank", 3);
        assertThat(rows.getFirst().get("EARLIER")).containsEntry("causeRank", 2);
        assertThat(rows.getFirst().get("EARLIER_TYPE_RANKED")).containsEntry("causeRank", 1);
        assertThat(rows.getFirst().get("EARLIER_TYPED")).containsEntry("causeRank", 1);
        @SuppressWarnings("unchecked")
        var shares = (Map<String, Double>) summary.get("EARLIER").get("top20NeighbourShares");
        assertThat(shares)
                .containsEntry("TRUE_CAUSE", 0.333)
                .containsEntry("PROBABLE_DUPLICATE", 0.333)
                .containsEntry("NEGATIVE", 0.333);
    }

    @Test
    void skipsPairsWithoutEmbeddingsAndReportsNotFound() {
        var target = point("effect", "MARKET_MOVEMENT", 2, new float[] {1, 0}, Set.of(), Set.of(), "A02");
        var other = point("other", "MARKET_MOVEMENT", 1, new float[] {0, 1}, Set.of(), Set.of(), "A03");

        var result = CausalBenchmarkSemanticEvaluator.evaluate(
                List.of(target, other),
                List.of(
                        new PairSpec("P01", Set.of("missing"), Set.of("other"), Set.of()),
                        new PairSpec("P02", Set.of("effect"), Set.of("absent"), Set.of())),
                (a, b) -> true);

        @SuppressWarnings("unchecked")
        var rows = (List<Map<String, Object>>) result.get("pairs");
        assertThat(rows.get(0)).containsEntry("skipped", "NO_EFFECT_EMBEDDING");
        assertThat(rows.get(1)).containsEntry("skipped", "NO_CAUSE_EMBEDDING");
    }

    @Test
    void classifiesSameAssetAndMeanIsUnitLength() {
        var target = point("t", "MARKET_MOVEMENT", 2, new float[] {1, 0}, Set.of("Bitcoin"), Set.of("Bitcoin"), "A25");
        var sameAsset = point(
                "s", "MARKET_MOVEMENT", 1, new float[] {1, 0}, Set.of("Bitcoin", "Strategy"), Set.of("Bitcoin"), "A10");

        assertThat(CausalBenchmarkSemanticEvaluator.classify(
                        target, sameAsset, new PairSpec("P13", Set.of("t"), Set.of("c"), Set.of())))
                .isEqualTo(NeighbourClass.SAME_ASSET);
        var mean = CausalBenchmarkSemanticEvaluator.meanUnit(List.of(new float[] {3, 0}, new float[] {0, 4}));
        assertThat(mean[0] * mean[0] + mean[1] * mean[1]).isCloseTo(1f, Offset.offset(1e-6f));
    }

    private static EventPoint point(
            String id, String type, int day, float[] vector, Set<String> entities, Set<String> assets, String article) {
        var unit = CausalBenchmarkSemanticEvaluator.meanUnit(List.of(vector));
        return new EventPoint(id, type, T0.plusSeconds(86_400L * day), unit, entities, assets, Set.of(article));
    }
}
