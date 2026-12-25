package dev.vlfors.chainnews.candidates.internal.application.generation;

import dev.vlfors.chainnews.candidates.internal.application.port.CandidateGenerationStore.SelectedPair;
import dev.vlfors.chainnews.candidates.internal.domain.CandidateSignals;
import dev.vlfors.chainnews.candidates.internal.domain.DiscoveryChannel;
import dev.vlfors.chainnews.candidates.internal.domain.Fingerprint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** One source found by several channels becomes one pair. Channel quotas are counted before this merge. */
public final class SelectedSourceMerger {
    private SelectedSourceMerger() {}

    public static List<SelectedPair> merge(List<SelectedPair> pairs) {
        var order = new ArrayList<UUID>();
        var merged = new LinkedHashMap<UUID, SelectedPair>();
        for (var pair : pairs) {
            var id = pair.source().eventId();
            var previous = merged.get(id);
            if (previous == null) {
                order.add(id);
                merged.put(id, pair);
            } else {
                merged.put(id, combine(previous, pair));
            }
        }
        var result = new ArrayList<SelectedPair>();
        var rank = 1;
        for (var id : order) {
            var pair = merged.get(id);
            var selectedRank = rank++;
            result.add(new SelectedPair(
                    pair.source(),
                    pair.signals(),
                    selectedRank,
                    pair.evaluationFingerprint(),
                    pair.origin(),
                    pair.channels()));
        }
        return List.copyOf(result);
    }

    private static SelectedPair combine(SelectedPair left, SelectedPair right) {
        var origins = new LinkedHashSet<String>();
        for (var part : (left.origin() + "+" + right.origin()).split("\\+")) {
            if (!part.isBlank()) origins.add(part);
        }
        var origin = String.join("+", origins);
        var reasons = new LinkedHashSet<String>();
        reasons.addAll(left.signals().reasonCodes());
        reasons.addAll(right.signals().reasonCodes());
        var signals = new CandidateSignals(
                max(left.signals().temporalProximityScore(), right.signals().temporalProximityScore()),
                max(left.signals().entityOverlapScore(), right.signals().entityOverlapScore()),
                max(left.signals().typeCompatibilityScore(), right.signals().typeCompatibilityScore()),
                maxCount(left.signals().sharedEntityCount(), right.signals().sharedEntityCount()),
                minDistance(
                        left.signals().timeDistanceSeconds(), right.signals().timeDistanceSeconds()),
                max(left.signals().score(), right.signals().score()),
                List.copyOf(reasons));
        var fingerprints = List.of(
                        left.evaluationFingerprint().value(),
                        right.evaluationFingerprint().value())
                .stream()
                .sorted()
                .toList();
        var fingerprint = Fingerprint.sha256(origin + "|" + String.join("|", fingerprints));
        var channels = Stream.concat(left.channels().stream(), right.channels().stream())
                .collect(Collectors.toMap(
                        channel -> channel.channel() + "|" + channel.channelVersion(),
                        channel -> channel,
                        (first, ignored) -> first,
                        LinkedHashMap::new))
                .values()
                .stream()
                .sorted(Comparator.comparing(DiscoveryChannel::channel).thenComparing(DiscoveryChannel::channelVersion))
                .toList();
        return new SelectedPair(left.source(), signals, left.rank(), fingerprint, origin, channels);
    }

    private static Double max(Double left, Double right) {
        if (left == null) return right;
        if (right == null) return left;
        return Math.max(left, right);
    }

    private static Integer maxCount(Integer left, Integer right) {
        if (left == null) return right;
        if (right == null) return left;
        return Math.max(left, right);
    }

    private static Long minDistance(Long left, Long right) {
        if (left == null) return right;
        if (right == null) return left;
        return Math.min(left, right);
    }
}
