package dev.vlfors.chainnews.causality.internal.application.analysis;

import dev.vlfors.chainnews.causality.internal.application.port.AnalysisTokenEstimator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic evidence-first, overlap-aware packing. Age orders work only inside the same
 * evidence class; it cannot make a search hypothesis overtake a grounded pair. Further whole
 * groups of the same route are added by evidence class and minimal marginal tokens while every
 * hard limit holds.
 */
public final class BatchAssembler {
    public static final Comparator<PlannedGroup> FAIRNESS = Comparator.comparing(PlannedGroup::readyAt)
            .thenComparing(group -> group.chunk().group().targetEventId().toString())
            .thenComparing(group -> group.chunk().group().runId().toString())
            .thenComparingInt(group -> group.chunk().chunkIndex());
    private final AnalysisSettings settings;
    private final AnalysisTokenEstimator estimator;

    public BatchAssembler(AnalysisSettings settings, AnalysisTokenEstimator estimator) {
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.estimator = Objects.requireNonNull(estimator, "estimator must not be null");
    }

    public record Assembly(
            List<PlannedGroup> selected,
            List<PlannedGroup> released,
            long estimatedInputTokens,
            long estimatedOutputTokens) {}

    public Assembly assemble(List<PlannedGroup> candidates) {
        if (candidates.isEmpty()) return new Assembly(List.of(), List.of(), 0, 0);
        var evidenceOrder = Comparator.comparingInt(PlannedGroup::evidencePriority)
                .reversed()
                .thenComparing(FAIRNESS);
        var ordered = candidates.stream().sorted(evidenceOrder).toList();
        var seed = ordered.getFirst();
        var state = new State();
        if (!state.fits(seed)) {
            throw new IllegalStateException("planned seed group exceeds batch limits");
        }
        state.add(seed);
        var remaining = new ArrayList<>(ordered.subList(1, Math.min(ordered.size(), settings.planningWindow())));
        remaining.removeIf(group -> group.route() != seed.route());
        while (!remaining.isEmpty()) {
            PlannedGroup best = null;
            long bestMarginal = 0;
            long bestReused = 0;
            for (var group : remaining) {
                if (!state.fits(group)) continue;
                var marginal = state.marginalTokens(group);
                var reused = state.reusedTokens(group);
                if (best == null
                        || group.evidencePriority() > best.evidencePriority()
                        || group.evidencePriority() == best.evidencePriority()
                                && (marginal < bestMarginal
                                        || marginal == bestMarginal
                                                && (reused > bestReused
                                                        || reused == bestReused
                                                                && FAIRNESS.compare(group, best) < 0))) {
                    best = group;
                    bestMarginal = marginal;
                    bestReused = reused;
                }
            }
            if (best == null) break;
            state.add(best);
            remaining.remove(best);
        }
        var selected = List.copyOf(state.groups);
        var released =
                candidates.stream().filter(group -> !selected.contains(group)).toList();
        return new Assembly(selected, released, state.inputTokens(), estimator.outputTokens(state.pairs));
    }

    /** Tokens of the seed alone; used to choose chunk sizes before assembly. */
    public boolean fitsAlone(PlannedGroup group) {
        return new State().fits(group);
    }

    private final class State {
        private final List<PlannedGroup> groups = new ArrayList<>();
        private final Set<String> events = new HashSet<>();
        private final Set<String> evidence = new HashSet<>();
        private final Set<UUID> targets = new HashSet<>();
        private final Map<UUID, Integer> sourcesPerTarget = new HashMap<>();
        private final Set<String> candidates = new HashSet<>();
        private long catalogTokens;
        private int pairs;

        boolean fits(PlannedGroup group) {
            if (group.pairs().stream().anyMatch(pair -> candidates.contains(candidateKey(pair)))) return false;
            var targetId = group.chunk().group().targetEventId();
            if (!targets.contains(targetId) && targets.size() + 1 > settings.maxTargetsPerBatch()) return false;
            if (sourcesPerTarget.getOrDefault(targetId, 0) + group.pairs().size() > settings.maxSourcesPerTarget())
                return false;
            var newEvents = group.catalogEvents().keySet().stream()
                    .filter(key -> !events.contains(key))
                    .count();
            var newEvidence = group.catalogEvidence().keySet().stream()
                    .filter(key -> !evidence.contains(key))
                    .count();
            return pairs + group.pairs().size() <= settings.maxPairsPerBatch()
                    && events.size() + newEvents <= settings.maxUniqueEventsPerBatch()
                    && evidence.size() + newEvidence <= settings.maxEvidencePerBatch()
                    && inputTokens() + marginalTokens(group) <= settings.maxEstimatedInputTokens()
                    && estimator.outputTokens(pairs + group.pairs().size()) <= settings.maxEstimatedOutputTokens();
        }

        long marginalTokens(PlannedGroup group) {
            long tokens = (long) group.pairs().size() * estimator.pairInputTokens();
            for (var entry : group.catalogEvents().entrySet()) {
                if (!events.contains(entry.getKey())) tokens += estimator.eventTokens(entry.getValue());
            }
            for (var entry : group.catalogEvidence().entrySet()) {
                if (!evidence.contains(entry.getKey())) tokens += estimator.evidenceTokens(entry.getValue());
            }
            return tokens;
        }

        long reusedTokens(PlannedGroup group) {
            long tokens = 0;
            for (var entry : group.catalogEvents().entrySet()) {
                if (events.contains(entry.getKey())) tokens += estimator.eventTokens(entry.getValue());
            }
            for (var entry : group.catalogEvidence().entrySet()) {
                if (evidence.contains(entry.getKey())) tokens += estimator.evidenceTokens(entry.getValue());
            }
            return tokens;
        }

        void add(PlannedGroup group) {
            catalogTokens += marginalTokens(group);
            groups.add(group);
            events.addAll(group.catalogEvents().keySet());
            evidence.addAll(group.catalogEvidence().keySet());
            var targetId = group.chunk().group().targetEventId();
            targets.add(targetId);
            sourcesPerTarget.merge(targetId, group.pairs().size(), Integer::sum);
            group.pairs().forEach(pair -> candidates.add(candidateKey(pair)));
            pairs += group.pairs().size();
        }

        long inputTokens() {
            return estimator.fixedInputTokens() + catalogTokens;
        }

        private String candidateKey(PlannedGroup.PlannedPair pair) {
            return pair.pair().candidateId() + ":" + pair.pair().lifecycleVersion();
        }
    }
}
