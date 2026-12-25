package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePoolReader;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEntityRole;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** Applies anchor, per-anchor and global deterministic bounds. */
public final class BoundedCandidatePool {
    private final CandidatePoolReader reader;
    private final CandidateRankingPolicy ranking;
    private final CommonEntityPolicy commonPolicy;
    private final int maxAnchors;
    private final int maxSourcesPerAnchor;
    private final int maxPoolSize;
    private final int hubFanOut;
    private final int maxProvisionalAnchors;

    public BoundedCandidatePool(
            CandidatePoolReader reader,
            CandidateRankingPolicy ranking,
            CommonEntityPolicy commonPolicy,
            int maxAnchors,
            int maxSourcesPerAnchor,
            int maxPoolSize) {
        this(reader, ranking, commonPolicy, maxAnchors, maxSourcesPerAnchor, maxPoolSize, 0, 0);
    }

    public BoundedCandidatePool(
            CandidatePoolReader reader,
            CandidateRankingPolicy ranking,
            CommonEntityPolicy commonPolicy,
            int maxAnchors,
            int maxSourcesPerAnchor,
            int maxPoolSize,
            int hubFanOut) {
        this(reader, ranking, commonPolicy, maxAnchors, maxSourcesPerAnchor, maxPoolSize, hubFanOut, 0);
    }

    /**
     * @param hubFanOut events per confirmed entity from which it weighs like a common entity; 0 disables (REL-36)
     * @param maxProvisionalAnchors quota of provisional anchors per target when the REL-37 flag is on
     */
    public BoundedCandidatePool(
            CandidatePoolReader reader,
            CandidateRankingPolicy ranking,
            CommonEntityPolicy commonPolicy,
            int maxAnchors,
            int maxSourcesPerAnchor,
            int maxPoolSize,
            int hubFanOut,
            int maxProvisionalAnchors) {
        this.reader = reader;
        this.ranking = ranking;
        this.commonPolicy = commonPolicy;
        this.maxAnchors = maxAnchors;
        this.maxSourcesPerAnchor = maxSourcesPerAnchor;
        this.maxPoolSize = maxPoolSize;
        if (hubFanOut < 0) throw new IllegalArgumentException("hubFanOut must not be negative");
        this.hubFanOut = hubFanOut;
        if (maxProvisionalAnchors < 0) throw new IllegalArgumentException("maxProvisionalAnchors must not be negative");
        this.maxProvisionalAnchors = maxProvisionalAnchors;
    }

    public Result build(CandidateEventFacts target) {
        var anchors = target.entities().stream()
                .filter(it -> !it.provisional() && it.recognized())
                .collect(Collectors.groupingBy(
                        CandidateEventFacts.EntityFact::entityId, LinkedHashMap::new, Collectors.toList()))
                .values()
                .stream()
                .map(this::anchor)
                .sorted(ANCHOR_ORDER)
                .limit(maxAnchors)
                .toList();
        var union = new LinkedHashMap<UUID, CandidateEventFacts>();
        var funnel = new TreeMap<String, Long>();
        for (var anchor : anchors) {
            countFunnel(funnel, reader.funnel(target, anchor.entityId(), anchor.groupKey(), false));
            for (var source : reader.findSources(target, anchor.entityId(), anchor.groupKey(), maxSourcesPerAnchor)) {
                union.putIfAbsent(source.eventId(), source);
            }
        }
        // REL-37: provisional anchors after the confirmed ones, under their own per-target quota.
        var provisionalAnchors = ranking.anchorableProvisionalIds(target).stream()
                .sorted(Comparator.comparing(UUID::toString))
                .limit(maxProvisionalAnchors)
                .toList();
        for (var anchor : provisionalAnchors) {
            countFunnel(funnel, reader.funnel(target, anchor, null, true));
            reader.findSourcesByProvisionalAnchor(target, anchor, maxSourcesPerAnchor)
                    .forEach(source -> union.putIfAbsent(source.eventId(), source));
        }
        var before = union.size();
        var hubs = hubFanOut == 0
                ? Set.<UUID>of()
                : reader.highFanOutEntities(
                        target.entities().stream()
                                .filter(it -> !it.provisional())
                                .map(CandidateEventFacts.EntityFact::entityId)
                                .toList(),
                        hubFanOut);
        var ineligible = union.values().stream()
                .map(source -> ranking.evaluate(source, target, hubs))
                .filter(evaluation -> !evaluation.eligible())
                .collect(Collectors.groupingBy(
                        CandidateRankingPolicy.Evaluation::reason, TreeMap::new, Collectors.counting()));
        var ranked = ranking.rank(target, new ArrayList<>(union.values()), hubs);
        var truncated = ranked.size() > maxPoolSize;
        var includedIds = ranked.stream()
                .limit(maxPoolSize)
                .map(CandidateRankingPolicy.RankedCandidate::sourceEventId)
                .collect(Collectors.toSet());
        var sources = union.values().stream()
                .filter(it -> includedIds.contains(it.eventId()))
                .sorted(Comparator.comparing(it -> ranked.stream()
                        .filter(r -> r.sourceEventId().equals(it.eventId()))
                        .findFirst()
                        .orElseThrow()
                        .rank()))
                .toList();
        var canonicalPool = sources.stream()
                .sorted(Comparator.comparing(it -> it.eventId().toString()))
                .map(it -> it.eventId() + ":" + it.fingerprint())
                .collect(Collectors.joining("|"));
        funnel.put("anchors.confirmed", (long) anchors.size());
        funnel.put("anchors.provisional", (long) provisionalAnchors.size());
        funnel.put("pool.union", (long) before);
        funnel.put(
                "policy.ineligible",
                ineligible.values().stream().mapToLong(Long::longValue).sum());
        funnel.put("policy.eligible", (long) ranked.size());
        funnel.put("pool.afterTruncation", (long) sources.size());
        return new Result(
                sources,
                before,
                sources.size(),
                truncated,
                Fingerprint.sha256(canonicalPool),
                ineligible,
                hubs,
                new PoolFunnel(funnel, emptiedAt(target, funnel, ranked.size())));
    }

    /** Per anchor: SQL reasons, plus sources that passed every filter but did not fit the per-anchor limit. */
    private void countFunnel(Map<String, Long> funnel, Map<String, Long> anchorFunnel) {
        anchorFunnel.forEach((reason, count) -> funnel.merge("sql." + reason, count, Long::sum));
        var passed = anchorFunnel.getOrDefault("PASSED", 0L);
        funnel.merge("sql.perAnchorLimitDropped", Math.max(0, passed - maxSourcesPerAnchor), Long::sum);
    }

    private static String emptiedAt(CandidateEventFacts target, Map<String, Long> funnel, int eligible) {
        if (eligible > 0) return null;
        if (target.timeStart() == null) return "TARGET_MISSING_TIME";
        if (funnel.get("anchors.confirmed") + funnel.get("anchors.provisional") == 0) return "NO_ANCHORS";
        if (funnel.get("pool.union") > 0) return "POLICY";
        var shared = funnel.entrySet().stream()
                .filter(it -> it.getKey().startsWith("sql.") && !it.getKey().equals("sql.perAnchorLimitDropped"))
                .mapToLong(Map.Entry::getValue)
                .sum();
        return shared == 0 ? "NO_SHARED_SOURCES" : "SQL_PREFILTER";
    }

    /**
     * One deduplicated canonical entity of the target. It is COMMON when any of its roles is
     * COMMON, exactly as the pair weight treats it, and takes its minimum role priority.
     */
    private Anchor anchor(List<CandidateEventFacts.EntityFact> facts) {
        var common =
                facts.stream().anyMatch(it -> commonPolicy.classify(it) == CommonEntityPolicy.Classification.COMMON);
        var first = facts.stream()
                .min(Comparator.comparing(CandidateEventFacts.EntityFact::policyKey))
                .orElseThrow();
        return new Anchor(
                first.entityId(),
                common ? CommonEntityPolicy.Classification.COMMON : CommonEntityPolicy.Classification.REGULAR,
                facts.stream()
                        .mapToInt(BoundedCandidatePool::rolePriority)
                        .min()
                        .orElseThrow(),
                first.policyKey(),
                first.anchorGroupKey());
    }

    private static final Comparator<Anchor> ANCHOR_ORDER = Comparator.comparing(Anchor::classification)
            .thenComparingInt(Anchor::rolePriority)
            .thenComparing(Anchor::policyKey)
            .thenComparing(it -> it.entityId().toString());

    private static int rolePriority(CandidateEventFacts.EntityFact fact) {
        return fact.recognizedRole().orElse(null) == CandidateEntityRole.LOCATION ? 1 : 0;
    }

    private record Anchor(
            UUID entityId,
            CommonEntityPolicy.Classification classification,
            int rolePriority,
            String policyKey,
            String groupKey) {}

    /** {@code hubs}: confirmed target entities that weighed like common entities in this build (REL-36). */
    public record Result(
            List<CandidateEventFacts> sources,
            int sizeBefore,
            int sizeAfter,
            boolean truncated,
            Fingerprint fingerprint,
            Map<String, Long> ineligibleCounts,
            Set<UUID> hubs,
            PoolFunnel funnel) {
        public Result {
            sources = List.copyOf(sources);
            ineligibleCounts = Map.copyOf(ineligibleCounts);
            hubs = Set.copyOf(hubs);
            Objects.requireNonNull(funnel);
        }
    }
}
