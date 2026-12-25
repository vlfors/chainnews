package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewSchedulerTest {
    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");
    private static final ReviewAdmissionDecision ADMITTED = new ReviewAdmissionDecision(
            ReviewAdmissionDecision.Outcome.PRIMARY, 1, List.of("PRIMARY"), "review-admission-v1", false);

    @Test
    void lowerPriorityTargetCannotOvertakeTwoStrongerRequests() {
        var noisyTarget = UUID.randomUUID();
        var otherTarget = UUID.randomUUID();
        var firstNoisy = candidate(noisyTarget, 100, NOW.minusSeconds(30));
        var secondNoisy = candidate(noisyTarget, 99, NOW.minusSeconds(20));
        var other = candidate(otherTarget, 10, NOW.minusSeconds(10));

        var selection = new ReviewScheduler(2, Duration.ofMinutes(1))
                .schedule(List.of(firstNoisy, secondNoisy, other), NOW, false);

        assertThat(selection.selected()).containsExactly(firstNoisy, secondNoisy);
        assertThat(selection.pendingBudget()).containsExactly(other);
    }

    @Test
    void ageOrdersWithinAClassButCannotCrossPriorityClasses() {
        var old = candidate(UUID.randomUUID(), 1, NOW.minus(Duration.ofHours(2)));
        var fresh = candidate(UUID.randomUUID(), 100, NOW);

        var selection = new ReviewScheduler(1, Duration.ofMinutes(1)).schedule(List.of(fresh, old), NOW, true);

        assertThat(selection.selected()).containsExactly(fresh);
        assertThat(selection.dryRun()).isEqualTo(ReviewScheduler.DryRun.WOULD_CALL_TERRA);
    }

    @Test
    void equalPriorityRequestsRemainFairAcrossTargets() {
        var firstTarget = UUID.randomUUID();
        var otherTarget = UUID.randomUUID();
        var first = candidate(firstTarget, 90, NOW.minusSeconds(30));
        var second = candidate(firstTarget, 90, NOW.minusSeconds(20));
        var other = candidate(otherTarget, 90, NOW.minusSeconds(10));

        var selection =
                new ReviewScheduler(2, Duration.ofMinutes(1)).schedule(List.of(first, second, other), NOW, false);

        assertThat(selection.selected()).containsExactly(first, other);
        assertThat(selection.pendingBudget()).containsExactly(second);
    }

    private static ReviewScheduler.Candidate candidate(UUID target, int priority, Instant requestedAt) {
        return new ReviewScheduler.Candidate(UUID.randomUUID(), target, priority, requestedAt, ADMITTED);
    }
}
