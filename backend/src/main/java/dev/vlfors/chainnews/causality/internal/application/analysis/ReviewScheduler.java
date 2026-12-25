package dev.vlfors.chainnews.causality.internal.application.analysis;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** Pure scheduler: quota exhaustion changes dispatch state, never the semantic decision. */
public final class ReviewScheduler {
    public enum DryRun {
        WOULD_CALL_TERRA,
        WOULD_DEFER
    }

    public record Candidate(
            UUID requestId, UUID targetEventId, int priority, Instant requestedAt, ReviewAdmissionDecision admission) {}

    public record Selection(List<Candidate> selected, List<Candidate> pendingBudget, DryRun dryRun) {}

    private final int quota;
    private final Duration ageBoostEvery;

    public ReviewScheduler(int quota, Duration ageBoostEvery) {
        if (quota < 0) throw new IllegalArgumentException("quota must not be negative");
        this.quota = quota;
        this.ageBoostEvery = Objects.requireNonNull(ageBoostEvery);
        if (ageBoostEvery.isNegative() || ageBoostEvery.isZero())
            throw new IllegalArgumentException("ageBoostEvery must be positive");
    }

    public Selection schedule(List<Candidate> candidates, Instant now, boolean dryRun) {
        var ranked = candidates.stream()
                .filter(candidate -> candidate.admission().admitted())
                .sorted(Comparator.comparingInt(Candidate::priority)
                        .reversed()
                        .thenComparing(Comparator.comparingLong((Candidate c) -> ageBucket(c, now))
                                .reversed())
                        .thenComparing(Candidate::requestedAt)
                        .thenComparing(Candidate::requestId))
                .toList();
        // Fairness is applied only inside one admission priority. A weaker evidence class can never
        // overtake a stronger class merely because it belongs to another target or has waited longer.
        var eligible = new ArrayList<Candidate>(ranked.size());
        var byPriority = ranked.stream()
                .collect(Collectors.groupingBy(Candidate::priority, LinkedHashMap::new, Collectors.toList()));
        for (var priorityQueue : byPriority.values()) {
            var byTarget = priorityQueue.stream()
                    .collect(Collectors.groupingBy(Candidate::targetEventId, LinkedHashMap::new, Collectors.toList()));
            for (var position = 0; eligible.size() < ranked.size(); position++) {
                var added = false;
                for (var targetQueue : byTarget.values()) {
                    if (position < targetQueue.size()) {
                        eligible.add(targetQueue.get(position));
                        added = true;
                    }
                }
                if (!added) break;
            }
        }
        var selected = eligible.stream().limit(quota).toList();
        var deferred = eligible.stream().skip(quota).toList();
        return new Selection(selected, deferred, selected.isEmpty() ? DryRun.WOULD_DEFER : DryRun.WOULD_CALL_TERRA);
    }

    private long ageBucket(Candidate candidate, Instant now) {
        return Math.max(0, Duration.between(candidate.requestedAt(), now).dividedBy(ageBoostEvery));
    }
}
