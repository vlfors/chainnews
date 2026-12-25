package dev.vlfors.chainnews;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Offline estimate of a semantic candidate channel (REL-22 / CD-02): no LLM calls, only stored mention
 * embeddings. For every related benchmark pair it ranks earlier events by cosine similarity to the effect event
 * and reports where the true cause lands (recall@K) and what else fills the top K.
 */
final class CausalBenchmarkSemanticEvaluator {

    static final List<Integer> KS = List.of(5, 10, 20);

    /** An event: unit-normalised mean of its mention embeddings plus what is needed to classify neighbours. */
    record EventPoint(
            String eventId,
            String type,
            Instant time,
            float[] vector,
            Set<String> confirmedEntities,
            Set<String> assets,
            Set<String> articles) {}

    /** One benchmark pair: effect events, the true cause events, and articles of known non-causes. */
    record PairSpec(String pairId, Set<String> effectEvents, Set<String> causeEvents, Set<String> negativeArticles) {}

    enum Variant {
        ALL,
        EARLIER,
        EARLIER_TYPE_RANKED,
        EARLIER_TYPED
    }

    enum NeighbourClass {
        TRUE_CAUSE,
        PROBABLE_DUPLICATE,
        SAME_ASSET,
        NEGATIVE,
        OTHER
    }

    private CausalBenchmarkSemanticEvaluator() {}

    static float[] meanUnit(List<float[]> vectors) {
        var mean = new float[vectors.getFirst().length];
        for (var v : vectors) {
            for (var i = 0; i < mean.length; i++) {
                mean[i] += v[i];
            }
        }
        var norm = 0.0;
        for (var x : mean) {
            norm += x * x;
        }
        norm = Math.sqrt(norm);
        for (var i = 0; i < mean.length; i++) {
            mean[i] = norm == 0 ? 0 : (float) (mean[i] / norm);
        }
        return mean;
    }

    static Map<String, Object> evaluate(
            List<EventPoint> points, List<PairSpec> pairs, BiPredicate<String, String> typeAllowed) {
        var byId = new LinkedHashMap<String, EventPoint>();
        points.forEach(p -> byId.put(p.eventId(), p));
        var perPair = new ArrayList<Map<String, Object>>();
        var hits = new LinkedHashMap<Variant, int[]>();
        var junk = new LinkedHashMap<Variant, Map<NeighbourClass, Integer>>();
        var slots = new LinkedHashMap<Variant, Integer>();
        var evaluated = 0;
        for (var variant : Variant.values()) {
            hits.put(variant, new int[KS.size()]);
            var counts = new LinkedHashMap<NeighbourClass, Integer>();
            for (var c : NeighbourClass.values()) {
                counts.put(c, 0);
            }
            junk.put(variant, counts);
            slots.put(variant, 0);
        }
        for (var pair : pairs) {
            var row = new LinkedHashMap<String, Object>();
            row.put("pair", pair.pairId());
            var targets = pair.effectEvents().stream()
                    .map(byId::get)
                    .filter(p -> p != null)
                    .toList();
            if (targets.isEmpty() || pair.causeEvents().stream().noneMatch(byId::containsKey)) {
                row.put("skipped", targets.isEmpty() ? "NO_EFFECT_EMBEDDING" : "NO_CAUSE_EMBEDDING");
                perPair.add(row);
                continue;
            }
            evaluated++;
            for (var variant : Variant.values()) {
                Integer bestRank = null;
                List<Map<String, Object>> bestTop = List.of();
                for (var target : targets) {
                    var ranked = rank(target, points, variant, typeAllowed);
                    var rank = 0;
                    for (var i = 0; i < ranked.size(); i++) {
                        if (pair.causeEvents().contains(ranked.get(i).eventId())) {
                            rank = i + 1;
                            break;
                        }
                    }
                    if (bestRank == null || (rank > 0 && (bestRank == 0 || rank < bestRank))) {
                        bestRank = rank;
                        bestTop = top(target, ranked, pair, 10);
                    }
                    var maxK = KS.getLast();
                    for (var neighbour : ranked.subList(0, Math.min(maxK, ranked.size()))) {
                        junk.get(variant).merge(classify(target, neighbour, pair), 1, Integer::sum);
                    }
                    slots.merge(variant, Math.min(maxK, ranked.size()), Integer::sum);
                }
                for (var k = 0; k < KS.size(); k++) {
                    if (bestRank != null && bestRank > 0 && bestRank <= KS.get(k)) {
                        hits.get(variant)[k]++;
                    }
                }
                row.put(
                        variant.name(),
                        Map.of(
                                "causeRank",
                                bestRank == null || bestRank == 0 ? "NOT_FOUND" : bestRank,
                                "top10",
                                bestTop));
            }
            perPair.add(row);
        }
        var summary = new LinkedHashMap<String, Object>();
        summary.put("pairsEvaluated", evaluated);
        for (var variant : Variant.values()) {
            var recall = new LinkedHashMap<String, Object>();
            for (var k = 0; k < KS.size(); k++) {
                recall.put("recall@" + KS.get(k), hits.get(variant)[k] + "/" + evaluated);
            }
            var shares = new LinkedHashMap<String, Object>();
            var total = slots.get(variant);
            junk.get(variant)
                    .forEach(
                            (c, n) -> shares.put(c.name(), total == 0 ? 0.0 : Math.round(1000.0 * n / total) / 1000.0));
            recall.put("top" + KS.getLast() + "NeighbourShares", shares);
            summary.put(variant.name(), recall);
        }
        var result = new LinkedHashMap<String, Object>();
        result.put(
                "method",
                "cosine of unit-mean mention embeddings; ALL = every other event, EARLIER = time <= target,"
                        + " EARLIER_TYPE_RANKED = type compatibility is optional ranking only, EARLIER_TYPED = legacy gate");
        result.put("summary", summary);
        result.put("pairs", perPair);
        return result;
    }

    private static List<EventPoint> rank(
            EventPoint target, List<EventPoint> points, Variant variant, BiPredicate<String, String> typeAllowed) {
        var comparator = Comparator.comparingDouble((EventPoint p) -> -cosine(p.vector(), target.vector()))
                .thenComparing(EventPoint::eventId);
        if (variant == Variant.EARLIER_TYPE_RANKED) {
            comparator = Comparator.comparing((EventPoint p) -> !typeAllowed.test(p.type(), target.type()))
                    .thenComparing(comparator);
        }
        return points.stream()
                .filter(p -> !p.eventId().equals(target.eventId()))
                .filter(p -> variant == Variant.ALL
                        || (p.time() != null
                                && target.time() != null
                                && !p.time().isAfter(target.time())))
                .filter(p -> variant != Variant.EARLIER_TYPED || typeAllowed.test(p.type(), target.type()))
                .sorted(comparator)
                .toList();
    }

    private static List<Map<String, Object>> top(EventPoint target, List<EventPoint> ranked, PairSpec pair, int n) {
        var result = new ArrayList<Map<String, Object>>();
        for (var p : ranked.subList(0, Math.min(n, ranked.size()))) {
            result.add(Map.of(
                    "eventId",
                    p.eventId(),
                    "type",
                    String.valueOf(p.type()),
                    "articles",
                    p.articles(),
                    "cosine",
                    Math.round(1000.0 * cosine(p.vector(), target.vector())) / 1000.0,
                    "class",
                    classify(target, p, pair).name()));
        }
        return result;
    }

    static NeighbourClass classify(EventPoint target, EventPoint neighbour, PairSpec pair) {
        if (pair.causeEvents().contains(neighbour.eventId())) {
            return NeighbourClass.TRUE_CAUSE;
        }
        if (neighbour.type() != null
                && neighbour.type().equals(target.type())
                && !target.confirmedEntities().isEmpty()
                && target.confirmedEntities().equals(neighbour.confirmedEntities())) {
            return NeighbourClass.PROBABLE_DUPLICATE;
        }
        var sharedAssets = new HashSet<>(target.assets());
        sharedAssets.retainAll(neighbour.assets());
        if (!sharedAssets.isEmpty()) {
            return NeighbourClass.SAME_ASSET;
        }
        if (neighbour.articles().stream().anyMatch(pair.negativeArticles()::contains)) {
            return NeighbourClass.NEGATIVE;
        }
        return NeighbourClass.OTHER;
    }

    private static double cosine(float[] a, float[] b) {
        var dot = 0.0;
        for (var i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
        }
        return dot;
    }
}
