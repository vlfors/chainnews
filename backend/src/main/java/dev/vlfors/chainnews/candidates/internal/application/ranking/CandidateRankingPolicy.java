package dev.vlfors.chainnews.candidates.internal.application.ranking;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Pure eligibility, scoring and deterministic ranking policy. */
public final class CandidateRankingPolicy {
    public static final String PROBABLE_DUPLICATE = "PROBABLE_DUPLICATE";
    /** Shared anchor through an issuer/security or fund/underlying group, not through one entity (REL-31). */
    public static final String ANCHOR_GROUP = "ANCHOR_GROUP";
    /** Shared anchor through a provisional (unconfirmed, non-generic) entity only (REL-37, behind a flag). */
    public static final String PROVISIONAL_ANCHOR = "PROVISIONAL_ANCHOR";
    /**
     * REL-46: one side's time is only the publication fallback; the pair is exploratory and causality treats its
     * order as unknown.
     */
    public static final String PUBLICATION_TIME = "PUBLICATION_TIME";

    public static final String UNRESOLVED_CLASSIFICATION = "UNRESOLVED_CLASSIFICATION";
    /** A known taxonomy combination may lower priority, but never decides causal eligibility. */
    public static final String TYPE_COMPATIBILITY_LOW = "TYPE_COMPATIBILITY_LOW";

    public static final double UNKNOWN_TYPE_SCORE = 0.25;
    private final Settings settings;
    private final CandidateTypePolicy typePolicy;
    private final CommonEntityPolicy entityPolicy;

    public CandidateRankingPolicy(Settings settings, CandidateTypePolicy typePolicy, CommonEntityPolicy entityPolicy) {
        this.settings = Objects.requireNonNull(settings);
        this.typePolicy = Objects.requireNonNull(typePolicy);
        this.entityPolicy = Objects.requireNonNull(entityPolicy);
    }

    public Evaluation evaluate(CandidateEventFacts source, CandidateEventFacts target) {
        return evaluate(source, target, Set.of());
    }

    /**
     * @param hubs confirmed entities that anchor very many events (REL-36): they still anchor a pair but weigh
     *             like a common entity instead of being excluded
     */
    public Evaluation evaluate(CandidateEventFacts source, CandidateEventFacts target, Set<UUID> hubs) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        Objects.requireNonNull(hubs);
        if (source.eventId().equals(target.eventId())) return ineligible("SELF_PAIR");
        if (source.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT
                || target.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT)
            return ineligible("INCONSISTENT_EVENT");
        if (!searchable(source) || !searchable(target)) {
            return ineligible("NO_CANONICAL_ENTITY");
        }
        if (source.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.UNKNOWN
                || target.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.UNKNOWN)
            return ineligible("UNKNOWN_LIFECYCLE");
        if (source.lifecycleStatus() != CandidateEventFacts.LifecycleStatus.OCCURRED
                && source.lifecycleStatus() != CandidateEventFacts.LifecycleStatus.ONGOING)
            return ineligible("SOURCE_LIFECYCLE");
        if (target.lifecycleStatus() != CandidateEventFacts.LifecycleStatus.OCCURRED
                && target.lifecycleStatus() != CandidateEventFacts.LifecycleStatus.ONGOING)
            return ineligible("TARGET_LIFECYCLE");
        if (source.timeStart() == null || target.timeStart() == null) return ineligible("MISSING_TIME");
        if (granularityRank(source.timeGranularity()) > granularityRank(settings.maxTimeGranularity())
                || granularityRank(target.timeGranularity()) > granularityRank(settings.maxTimeGranularity()))
            return ineligible("TIME_GRANULARITY");
        if (source.timeStart().isAfter(target.timeStart())) return ineligible("SOURCE_AFTER_TARGET");

        Duration distance;
        Duration limit;
        if (source.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.OCCURRED) {
            if (source.timeEndExclusive() == null) return ineligible("MISSING_SOURCE_END");
            distance = source.timeEndExclusive().isBefore(target.timeStart())
                    ? Duration.between(source.timeEndExclusive(), target.timeStart())
                    : Duration.ZERO;
            limit = settings.window();
        } else {
            distance = Duration.between(source.timeStart(), target.timeStart());
            limit = settings.maxOngoingSourceAge();
        }
        if (distance.compareTo(limit) > 0) return ineligible("OUTSIDE_TIME_WINDOW");
        var unresolvedType = source.unresolvedClassification() || target.unresolvedClassification();
        // REL-124: classification is an optional retrieval feature. A zero taxonomy score cannot prove that an
        // open-world causal relation is impossible, so it affects ranking and audit only.
        var typeScore = unresolvedType
                ? UNKNOWN_TYPE_SCORE
                : Math.max(0, typePolicy.score(source.eventType(), target.eventType()));

        var sourceEntities = confirmedById(source);
        var targetEntities = confirmedById(target);
        var intersection = new LinkedHashSet<>(sourceEntities.keySet());
        intersection.retainAll(targetEntities.keySet());
        var bridged = bridgedGroups(sourceEntities, targetEntities, intersection);
        var sourceProvisional = anchorableProvisionalIds(source);
        var targetProvisional = anchorableProvisionalIds(target);
        var sharedProvisional = new LinkedHashSet<>(sourceProvisional);
        sharedProvisional.retainAll(targetProvisional);
        if (intersection.isEmpty() && bridged.isEmpty() && sharedProvisional.isEmpty()) {
            return ineligible("NO_SHARED_ENTITY");
        }
        if (entityPolicy.sameAssetOnly(source.eventType(), target.eventType(), sourceEntities, targetEntities)) {
            return ineligible("SAME_ASSET_ONLY");
        }
        if (probableDuplicate(source, target)) return ineligible(PROBABLE_DUPLICATE);
        var union = new LinkedHashSet<>(sourceEntities.keySet());
        union.addAll(targetEntities.keySet());
        double sharedWeight = 0;
        double unionWeight = 0;
        for (var id : union) {
            var weight = hubs.contains(id) || commonInEither(sourceEntities.get(id), targetEntities.get(id))
                    ? settings.commonEntityWeight()
                    : 1.0;
            unionWeight += weight;
            if (intersection.contains(id)) sharedWeight += weight;
        }
        // A group bridge counts like a common entity: a weaker anchor than one shared entity.
        sharedWeight += bridged.size() * settings.commonEntityWeight();
        // A provisional anchor also weighs like a common entity: an unconfirmed name is weak evidence (REL-37).
        var provisionalUnion = new LinkedHashSet<>(sourceProvisional);
        provisionalUnion.addAll(targetProvisional);
        unionWeight += provisionalUnion.size() * settings.commonEntityWeight();
        sharedWeight += sharedProvisional.size() * settings.commonEntityWeight();
        var overlap = Math.min(1.0, sharedWeight / unionWeight);
        var temporal = 1.0 - Math.min((double) distance.toSeconds() / Math.max(1, limit.toSeconds()), 1.0);
        var score = settings.temporalWeight() * temporal
                + settings.entityWeight() * overlap
                + settings.typeWeight() * typeScore;
        return new Evaluation(
                true,
                null,
                new CandidateSignals(
                        temporal,
                        overlap,
                        typeScore,
                        intersection.size() + bridged.size() + sharedProvisional.size(),
                        distance.toSeconds(),
                        score,
                        reasonCodes(
                                intersection,
                                bridged,
                                sharedProvisional,
                                source.publicationFallbackTime() || target.publicationFallbackTime(),
                                unresolvedType,
                                typeScore == 0)));
    }

    /**
     * Probable duplicate (candidate-entity-policy-v3): same type, identical non-empty confirmed (entity, role) sets and
     * start times at most {@link CommonEntityPolicy#DUPLICATE_WINDOW} apart in either direction (a restatement may
     * carry the effect's date). Unknown time is never a duplicate.
     */
    public boolean probableDuplicate(CandidateEventFacts source, CandidateEventFacts target) {
        if (source.timeStart() == null || target.timeStart() == null) return false;
        if (source.unresolvedClassification()
                || target.unresolvedClassification()
                || !entityPolicy.sameTypeSameEntityRoles(
                        source.eventType(), target.eventType(), confirmedById(source), confirmedById(target))) {
            return false;
        }
        return Duration.between(source.timeStart(), target.timeStart())
                        .abs()
                        .compareTo(CommonEntityPolicy.DUPLICATE_WINDOW)
                <= 0;
    }

    public List<RankedCandidate> rank(CandidateEventFacts target, List<CandidateEventFacts> sources) {
        return rank(target, sources, Set.of());
    }

    public List<RankedCandidate> rank(CandidateEventFacts target, List<CandidateEventFacts> sources, Set<UUID> hubs) {
        var eligible = new ArrayList<RankedCandidate>();
        for (var source : sources) {
            var evaluation = evaluate(source, target, hubs);
            if (evaluation.eligible()) eligible.add(new RankedCandidate(source.eventId(), evaluation.signals(), 0));
        }
        eligible.sort(ORDER);
        var result = new ArrayList<RankedCandidate>(eligible.size());
        for (int i = 0; i < eligible.size(); i++) {
            var item = eligible.get(i);
            result.add(new RankedCandidate(item.sourceEventId(), item.signals(), i + 1));
        }
        return List.copyOf(result);
    }

    private boolean commonInEither(
            List<CandidateEventFacts.EntityFact> left, List<CandidateEventFacts.EntityFact> right) {
        return (left != null
                        && left.stream()
                                .anyMatch(it -> entityPolicy.classify(it) == CommonEntityPolicy.Classification.COMMON))
                || (right != null
                        && right.stream()
                                .anyMatch(it -> entityPolicy.classify(it) == CommonEntityPolicy.Classification.COMMON));
    }

    /** Anchor groups both events reach through different confirmed entities (no shared entity in that group). */
    private static Set<String> bridgedGroups(
            Map<UUID, List<CandidateEventFacts.EntityFact>> source,
            Map<UUID, List<CandidateEventFacts.EntityFact>> target,
            Set<UUID> sharedIds) {
        var sourceGroups = groups(source);
        sourceGroups.retainAll(groups(target));
        for (var id : sharedIds) {
            source.get(id).forEach(fact -> {
                if (fact.anchorGroupKey() != null) sourceGroups.remove(fact.anchorGroupKey());
            });
        }
        return sourceGroups;
    }

    private static Set<String> groups(Map<UUID, List<CandidateEventFacts.EntityFact>> facts) {
        var result = new HashSet<String>();
        facts.values()
                .forEach(list -> list.forEach(fact -> {
                    if (fact.anchorGroupKey() != null) result.add(fact.anchorGroupKey());
                }));
        return result;
    }

    private static List<String> reasonCodes(
            Set<UUID> shared,
            Set<String> bridged,
            Set<UUID> sharedProvisional,
            boolean publicationTime,
            boolean unresolvedClassification,
            boolean lowTypeCompatibility) {
        var codes = new ArrayList<String>();
        codes.add("ELIGIBLE");
        if (!bridged.isEmpty()) codes.add(ANCHOR_GROUP);
        if (shared.isEmpty() && bridged.isEmpty() && !sharedProvisional.isEmpty()) codes.add(PROVISIONAL_ANCHOR);
        if (publicationTime) codes.add(PUBLICATION_TIME);
        if (unresolvedClassification) codes.add(UNRESOLVED_CLASSIFICATION);
        if (lowTypeCompatibility) codes.add(TYPE_COMPATIBILITY_LOW);
        return List.copyOf(codes);
    }

    /** Event usable by search: a confirmed anchor, or (flag on) a provisional entity that may anchor. */
    private boolean searchable(CandidateEventFacts facts) {
        return facts.candidateEligibility() == CandidateEventFacts.CandidateEligibility.ELIGIBLE
                || !anchorableProvisionalIds(facts).isEmpty();
    }

    public boolean provisionalAnchorsEnabled() {
        return settings.provisionalAnchors();
    }

    /** Provisional entities that may anchor search; always empty while the REL-37 flag is off. */
    public Set<UUID> anchorableProvisionalIds(CandidateEventFacts facts) {
        if (!settings.provisionalAnchors()) return Set.of();
        var result = new LinkedHashSet<UUID>();
        facts.entities().stream()
                .filter(entityPolicy::anchorableProvisional)
                .forEach(fact -> result.add(fact.entityId()));
        return result;
    }

    private static Map<UUID, List<CandidateEventFacts.EntityFact>> confirmedById(CandidateEventFacts facts) {
        var result = new HashMap<UUID, List<CandidateEventFacts.EntityFact>>();
        facts.entities().stream()
                .filter(it -> !it.provisional() && it.recognized())
                .forEach(it -> result.computeIfAbsent(it.entityId(), ignored -> new ArrayList<>())
                        .add(it));
        return result;
    }

    private static int granularityRank(CandidateEventFacts.TimeGranularity value) {
        return switch (value) {
            case INSTANT -> 0;
            case DAY -> 1;
            case MONTH -> 2;
            case YEAR -> 3;
            case UNKNOWN -> 4;
        };
    }

    private static Evaluation ineligible(String reason) {
        return new Evaluation(false, reason, new CandidateSignals(null, null, null, null, null, null, List.of(reason)));
    }

    public static final Comparator<RankedCandidate> ORDER = Comparator.comparingDouble(
                    (RankedCandidate it) -> it.signals().score())
            .reversed()
            .thenComparing(Comparator.comparingDouble(
                            (RankedCandidate it) -> it.signals().entityOverlapScore())
                    .reversed())
            .thenComparing(
                    Comparator.comparingInt((RankedCandidate it) -> it.signals().sharedEntityCount())
                            .reversed())
            .thenComparingLong(it -> it.signals().timeDistanceSeconds())
            .thenComparing(it -> it.sourceEventId().toString());

    /** {@code provisionalAnchors}: REL-37 flag, provisional non-generic entities may anchor search. */
    public record Settings(
            Duration window,
            CandidateEventFacts.TimeGranularity maxTimeGranularity,
            Duration maxOngoingSourceAge,
            double temporalWeight,
            double entityWeight,
            double typeWeight,
            double commonEntityWeight,
            boolean provisionalAnchors) {
        public Settings(
                Duration window,
                CandidateEventFacts.TimeGranularity maxTimeGranularity,
                Duration maxOngoingSourceAge,
                double temporalWeight,
                double entityWeight,
                double typeWeight,
                double commonEntityWeight) {
            this(
                    window,
                    maxTimeGranularity,
                    maxOngoingSourceAge,
                    temporalWeight,
                    entityWeight,
                    typeWeight,
                    commonEntityWeight,
                    false);
        }

        public Settings {
            if (window.isNegative()
                    || window.isZero()
                    || maxOngoingSourceAge.isNegative()
                    || maxOngoingSourceAge.isZero()) throw new IllegalArgumentException("time limits must be positive");
            if (temporalWeight < 0
                    || entityWeight < 0
                    || typeWeight < 0
                    || temporalWeight + entityWeight + typeWeight <= 0)
                throw new IllegalArgumentException("invalid weights");
            var sum = temporalWeight + entityWeight + typeWeight;
            temporalWeight /= sum;
            entityWeight /= sum;
            typeWeight /= sum;
            if (commonEntityWeight <= 0 || commonEntityWeight > 1)
                throw new IllegalArgumentException("commonEntityWeight must be in (0,1]");
        }
    }

    public record Evaluation(boolean eligible, String reason, CandidateSignals signals) {}

    public record RankedCandidate(UUID sourceEventId, CandidateSignals signals, int rank) {}
}
