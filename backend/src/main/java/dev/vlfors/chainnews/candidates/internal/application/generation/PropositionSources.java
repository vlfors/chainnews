package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidatePropositionLinkStore.PropositionSource;
import dev.vlfors.chainnews.candidates.internal.application.ranking.CandidateRankingPolicy;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * REL-68: every active positive proposition shares one quota. There is no EXPLICIT-first order
 * and no separate IMPLIED quota. A proposition does not accept a relation.
 */
final class PropositionSources {
    static final String REASON = "PROPOSITION";

    private PropositionSources() {}

    static Selection select(
            CandidateEventFacts target,
            List<PropositionSource> sources,
            Set<UUID> searchSelected,
            int limit,
            Function<UUID, Optional<CandidateEventFacts>> facts,
            CandidateRankingPolicy ranking) {
        var only = new ArrayList<Pair>();
        var quotaRejected = new ArrayList<Pair>();
        var ineligible = new TreeMap<String, Long>();
        var inputs = new ArrayList<String>();
        var admitted = 0;
        for (var proposition : sources) {
            var source = facts.apply(proposition.sourceEventId());
            inputs.add(proposition.sourceEventId() + ":" + proposition.linkFingerprint() + ":"
                    + source.map(value -> value.fingerprint().value()).orElse("missing"));
            if (searchSelected.contains(proposition.sourceEventId())) continue;
            var reason = source.isEmpty()
                    ? "PROPOSITION_SOURCE_FACTS_MISSING"
                    : rejection(source.orElseThrow(), target, ranking);
            if (reason == null && admitted >= limit) {
                ineligible.merge("PROPOSITION_LIMIT", 1L, Long::sum);
                quotaRejected.add(
                        new Pair(source.orElseThrow(), proposition, signals(source.orElseThrow(), target, ranking)));
                continue;
            }
            if (reason != null) {
                ineligible.merge(reason, 1L, Long::sum);
                continue;
            }
            admitted++;
            only.add(new Pair(source.orElseThrow(), proposition, signals(source.orElseThrow(), target, ranking)));
        }
        return new Selection(
                List.copyOf(only), List.copyOf(quotaRejected), Map.copyOf(ineligible), fingerprint(inputs));
    }

    private static Optional<Fingerprint> fingerprint(List<String> inputs) {
        if (inputs.isEmpty()) return Optional.empty();
        return Optional.of(
                Fingerprint.sha256("propositions-v2|" + inputs.stream().sorted().collect(Collectors.joining(","))));
    }

    private static String rejection(
            CandidateEventFacts source, CandidateEventFacts target, CandidateRankingPolicy ranking) {
        if (source.eventId().equals(target.eventId())) return "PROPOSITION_SELF_PAIR";
        if (source.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT
                || target.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT) {
            return "PROPOSITION_INCONSISTENT_EVENT";
        }
        if (source.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.UNKNOWN
                || target.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.UNKNOWN) {
            return "PROPOSITION_UNKNOWN_LIFECYCLE";
        }
        if (ranking.probableDuplicate(source, target)) return "PROPOSITION_PROBABLE_DUPLICATE";
        return null;
    }

    private static CandidateSignals signals(
            CandidateEventFacts source, CandidateEventFacts target, CandidateRankingPolicy ranking) {
        var codes = new ArrayList<String>();
        codes.add(REASON);
        var evaluation = ranking.evaluate(source, target);
        if (evaluation.eligible()) {
            var search = evaluation.signals();
            codes.addAll(search.reasonCodes());
            return new CandidateSignals(
                    search.temporalProximityScore(),
                    search.entityOverlapScore(),
                    search.typeCompatibilityScore(),
                    search.sharedEntityCount(),
                    search.timeDistanceSeconds(),
                    search.score(),
                    codes);
        }
        codes.add(evaluation.reason());
        var distance = source.timeStart() == null || target.timeStart() == null
                ? 0L
                : Duration.between(source.timeStart(), target.timeStart()).abs().toSeconds();
        return new CandidateSignals(0.0, 0.0, 0.0, 0, distance, 0.0, codes);
    }

    record Pair(CandidateEventFacts source, PropositionSource proposition, CandidateSignals signals) {}

    record Selection(
            List<Pair> only,
            List<Pair> quotaRejected,
            Map<String, Long> ineligible,
            Optional<Fingerprint> fingerprint) {}
}
