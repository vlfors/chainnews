package dev.vlfors.chainnews.events.internal.application.resolution.verification;

import dev.vlfors.chainnews.events.internal.application.extraction.EventModality;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class EventLifecycleStatusTest {

    @ParameterizedTest
    @CsvSource({"PLANNED, PLANNED", "ONGOING, ONGOING", "OCCURRED, OCCURRED"})
    void mapsActualAndPlannedModalities(EventModality modality, EventLifecycleStatus expected) {
        assertThat(EventLifecycleStatus.from(modality)).isEqualTo(expected);
    }

    @ParameterizedTest
    @EnumSource(
            value = EventModality.class,
            names = {"POSSIBLE", "DENIED"})
    void rejectsModalitiesThatNeverCreateEvents(EventModality modality) {
        assertThatIllegalArgumentException().isThrownBy(() -> EventLifecycleStatus.from(modality));
    }

    @ParameterizedTest
    @CsvSource({
        "PLANNED, PLANNED, PLANNED",
        "PLANNED, ONGOING, ONGOING",
        "PLANNED, OCCURRED, OCCURRED",
        "ONGOING, PLANNED, ONGOING",
        "ONGOING, OCCURRED, OCCURRED",
        "OCCURRED, PLANNED, OCCURRED",
        "OCCURRED, ONGOING, OCCURRED"
    })
    void advancesButNeverDowngrades(
            EventLifecycleStatus current, EventModality lateMention, EventLifecycleStatus expected) {
        assertThat(EventLifecycleStatus.aggregate(Optional.of(current), List.of(lateMention)))
                .isEqualTo(expected);
    }

    @Test
    void keepsCurrentStatusWhenNoMentionRemainsAssigned() {
        assertThat(EventLifecycleStatus.aggregate(Optional.of(EventLifecycleStatus.OCCURRED), List.of()))
                .isEqualTo(EventLifecycleStatus.OCCURRED);
    }

    @Test
    void derivesInitialStatusFromMostAdvancedMention() {
        assertThat(EventLifecycleStatus.aggregate(
                        Optional.empty(), List.of(EventModality.PLANNED, EventModality.ONGOING)))
                .isEqualTo(EventLifecycleStatus.ONGOING);
    }

    @Test
    void requiresAtLeastOneSource() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> EventLifecycleStatus.aggregate(Optional.empty(), List.of()));
    }
}
