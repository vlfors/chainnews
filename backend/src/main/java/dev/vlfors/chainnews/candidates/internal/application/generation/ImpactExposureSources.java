package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.domain.CandidateEventFacts;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.CausalSignature;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * REL-72: class overlap admits a source. Shared entity, type and time are not required.
 * Self-pairs and inconsistent or missing facts stay out. An impact-only hypothesis with two
 * occurred, explicitly stated intervals also needs the source interval to finish before the target starts;
 * explicit proposition and semantic channels remain available for overlapping events.
 */
public final class ImpactExposureSources {
    public static final String REASON = "IMPACT_EXPOSURE";
    public static final String ORIGIN = "IMPACT_EXPOSURE";

    private ImpactExposureSources() {}

    public record Candidate(CandidateEventFacts source, CausalSignature impact) {}

    public record Pair(CandidateEventFacts source, CausalSignature impact, int overlap, CandidateSignals signals) {}

    public record Selection(
            List<Pair> only,
            List<Pair> quotaRejected,
            Set<UUID> alsoOnSelected,
            Map<String, Long> ineligible,
            Optional<Fingerprint> fingerprint) {}

    public static Selection select(
            CandidateEventFacts target,
            CausalSignature exposure,
            List<Candidate> found,
            Set<UUID> alreadySelected,
            int quota) {
        var ranked = new ArrayList<Pair>();
        var ineligible = new TreeMap<String, Long>();
        var inputs = new ArrayList<String>();
        inputs.add(exposure.canonical());
        for (var candidate : found) {
            var source = candidate.source();
            var impact = candidate.impact();
            inputs.add(impact.canonical());
            if (source == null) {
                ineligible.merge("IMPACT_SOURCE_FACTS_MISSING", 1L, Long::sum);
                continue;
            }
            var reason = rejection(source, target);
            var overlap = exposure.overlap(impact);
            if (reason == null && overlap == 0) reason = "IMPACT_NO_CLASS_OVERLAP";
            if (reason != null) {
                ineligible.merge(reason, 1L, Long::sum);
                continue;
            }
            ranked.add(new Pair(source, impact, overlap, signals(overlap)));
        }
        ranked.sort(Comparator.comparingInt(Pair::overlap)
                .reversed()
                .thenComparingInt(pair -> temporalOrder(pair.source(), target))
                .thenComparingLong(pair -> temporalDistance(pair.source(), target))
                .thenComparing(pair -> pair.source().eventId().toString()));
        var only = new ArrayList<Pair>();
        var quotaRejected = new ArrayList<Pair>();
        var also = new LinkedHashSet<UUID>();
        for (var pair : ranked) {
            if (alreadySelected.contains(pair.source().eventId())) {
                also.add(pair.source().eventId());
                continue;
            }
            if (only.size() >= quota) {
                ineligible.merge("IMPACT_EXPOSURE_LIMIT", 1L, Long::sum);
                quotaRejected.add(pair);
                continue;
            }
            only.add(pair);
        }
        var fingerprint = inputs.isEmpty()
                ? Optional.<Fingerprint>empty()
                : Optional.of(Fingerprint.sha256(
                        "impact-exposure-v1|" + inputs.stream().sorted().collect(Collectors.joining(","))));
        return new Selection(
                List.copyOf(only), List.copyOf(quotaRejected), Set.copyOf(also), Map.copyOf(ineligible), fingerprint);
    }

    private static String rejection(CandidateEventFacts source, CandidateEventFacts target) {
        if (source.eventId().equals(target.eventId())) return "IMPACT_SELF_PAIR";
        if (source.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT
                || target.consistencyStatus() != CandidateEventFacts.ConsistencyStatus.CONSISTENT) {
            return "IMPACT_INCONSISTENT_EVENT";
        }
        if (source.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.OCCURRED
                && target.lifecycleStatus() == CandidateEventFacts.LifecycleStatus.OCCURRED
                && source.temporal().statedInterval()
                && target.temporal().statedInterval()
                && source.timeEndExclusive() != null
                && target.timeStart() != null
                && source.timeEndExclusive().isAfter(target.timeStart())) {
            return "IMPACT_TEMPORAL_ORDER_UNPROVEN";
        }
        return null;
    }

    private static CandidateSignals signals(int overlap) {
        var score = Math.min(1.0, overlap / 4.0);
        return new CandidateSignals(0.0, score, 0.0, 0, 0L, score, List.of(REASON));
    }

    /** Past sources rank before unknown-time sources, which rank before future sources. */
    private static int temporalOrder(CandidateEventFacts source, CandidateEventFacts target) {
        if (source.timeStart() == null || target.timeStart() == null) return 1;
        return source.timeStart().isAfter(target.timeStart()) ? 2 : 0;
    }

    private static long temporalDistance(CandidateEventFacts source, CandidateEventFacts target) {
        if (source.timeStart() == null || target.timeStart() == null) return Long.MAX_VALUE;
        try {
            return Math.abs(
                    Duration.between(source.timeStart(), target.timeStart()).toMillis());
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }
}
