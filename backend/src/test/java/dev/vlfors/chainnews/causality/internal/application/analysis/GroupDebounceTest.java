package dev.vlfors.chainnews.causality.internal.application.analysis;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class GroupDebounceTest {
    private static final Instant T0 = Instant.parse("2026-11-11T12:00:00Z");
    private final GroupDebounce debounce = new GroupDebounce(Duration.ofMinutes(5), Duration.ofMinutes(30));

    @Test
    void eachChangePushesAnalysisBackButNeverPastMaxWait() {
        assertThat(debounce.availableAt(true, T0, T0)).isEqualTo(T0.plusSeconds(300));
        // A new candidate 4 minutes later: quiet again for 5 minutes.
        assertThat(debounce.availableAt(true, T0.plusSeconds(240), T0)).isEqualTo(T0.plusSeconds(540));
        // A busy target: still analysed 30 minutes after its first unanalysed change.
        assertThat(debounce.availableAt(true, T0.plusSeconds(1_620), T0)).isEqualTo(T0.plusSeconds(1_800));
        assertThat(debounce.availableAt(true, T0.plusSeconds(2_000), T0)).isEqualTo(T0.plusSeconds(2_000));
    }

    @Test
    void backfillAndZeroQuietPeriodDoNotWait() {
        assertThat(debounce.availableAt(false, T0, T0)).isEqualTo(T0);
        assertThat(GroupDebounce.NONE.availableAt(true, T0, T0)).isEqualTo(T0);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new GroupDebounce(Duration.ofMinutes(10), Duration.ofMinutes(5)));
    }
}
