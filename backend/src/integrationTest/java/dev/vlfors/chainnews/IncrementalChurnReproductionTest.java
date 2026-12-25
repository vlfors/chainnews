package dev.vlfors.chainnews;

import dev.vlfors.chainnews.causality.internal.application.analysis.GroupDebounce;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Fixed-clock offline reproduction of the incremental generation sequence from REL-106. */
class IncrementalChurnReproductionTest {
    private static final Instant START = Instant.parse("2026-11-14T17:52:45Z");
    private static final List<Duration> ARRIVALS =
            List.of(Duration.ZERO, Duration.ofSeconds(30), Duration.ofSeconds(60));

    @Test
    void productionQuietTimeSupersedesIntermediateGenerationsBeforeTheScriptedProvider() {
        var result = run(new GroupDebounce(Duration.ofMinutes(5), Duration.ofMinutes(30)));

        assertThat(result.providerAttemptIds()).containsExactly(id("provider:3"));
        assertThat(result.supersededBeforeDispatch()).isEqualTo(2);
        assertThat(result.currentCalls()).isEqualTo(1);
    }

    @Test
    void explicitZeroQuietDispatchesEveryIntermediateGenerationAndClassifiesTheBypass() {
        var production = run(new GroupDebounce(Duration.ofMinutes(5), Duration.ofMinutes(30)));
        var zero = run(new GroupDebounce(Duration.ZERO, Duration.ofMinutes(30)));

        assertThat(zero.providerAttemptIds()).containsExactly(id("provider:1"), id("provider:2"), id("provider:3"));
        assertThat(zero.currentCalls()).isEqualTo(3);
        assertThat(classify(production, zero)).isEqualTo(Diagnosis.CONFIGURATION_BYPASSED_EXISTING_CONTROLS);
    }

    private static Result run(GroupDebounce debounce) {
        var provider = new ScriptedProvider();
        var groups = new ArrayList<Generation>();
        var pendingSince = START;
        for (int index = 0; index < ARRIVALS.size(); index++) {
            var generation = index + 1;
            var at = START.plus(ARRIVALS.get(index));
            groups.forEach(Generation::supersede);
            var current = new Generation(generation, debounce.availableAt(true, at, pendingSince));
            groups.add(current);
            provider.dispatchIfCurrentAndDue(current, at);
        }
        var last = groups.getLast();
        provider.dispatchIfCurrentAndDue(last, last.availableAt());
        return new Result(
                provider.attemptIds(),
                (int) groups.stream()
                        .filter(Generation::supersededWithoutDispatch)
                        .count(),
                provider.attemptIds().size());
    }

    private static Diagnosis classify(Result production, Result zero) {
        if (production.currentCalls() == 1 && zero.currentCalls() > production.currentCalls()) {
            return Diagnosis.CONFIGURATION_BYPASSED_EXISTING_CONTROLS;
        }
        return Diagnosis.CURRENT_WORK_EXCEEDS_CAPACITY;
    }

    private enum Diagnosis {
        CONFIGURATION_BYPASSED_EXISTING_CONTROLS,
        CURRENT_WORK_EXCEEDS_CAPACITY
    }

    private record Result(List<UUID> providerAttemptIds, int supersededBeforeDispatch, int currentCalls) {}

    private static final class Generation {
        private final int number;
        private final Instant availableAt;
        private boolean current = true;
        private boolean dispatched;

        private Generation(int number, Instant availableAt) {
            this.number = number;
            this.availableAt = availableAt;
        }

        void supersede() {
            current = false;
        }

        Instant availableAt() {
            return availableAt;
        }

        boolean supersededWithoutDispatch() {
            return !current && !dispatched;
        }
    }

    private static final class ScriptedProvider {
        private final List<UUID> attemptIds = new ArrayList<>();

        void dispatchIfCurrentAndDue(Generation generation, Instant now) {
            if (!generation.current || generation.dispatched || now.isBefore(generation.availableAt)) return;
            generation.dispatched = true;
            attemptIds.add(id("provider:" + generation.number));
        }

        List<UUID> attemptIds() {
            return List.copyOf(attemptIds);
        }
    }

    private static UUID id(String value) {
        return UUID.nameUUIDFromBytes(("rel-106:" + value).getBytes(StandardCharsets.UTF_8));
    }
}
